package com.recruitment.candidateservice;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Integration tests across component boundaries in candidate-service: security filter, controller,
 * CandidateService, file store, the background parse worker, the database, and (for interviewers)
 * a real HTTP call to a stand-in application-service.
 */
@SpringBootTest
@AutoConfigureMockMvc
class CandidateApiIntegrationTest {

    private static final MediaType JSON_V1 = MediaType.parseMediaType("application/json;version=1.0");
    private static final String SECRET = "change-this-to-a-long-random-secret-key-for-production";
    private static final String HR_ID = "10000000-0000-4000-8000-000000000002";
    private static final String INTERVIEWER_ID = "10000000-0000-4000-8000-000000000003";

    /** Body the stand-in application-service returns for GET /api/applications?candidateId=. */
    private static final AtomicReference<String> ASSIGNED_ITEMS = new AtomicReference<>("{\"items\":[]}");
    private static final HttpServer APPLICATION_SERVICE = startApplicationServiceStub();

    @Autowired
    private MockMvc mockMvc;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @DynamicPropertySource
    static void applicationServiceUrl(DynamicPropertyRegistry registry) {
        registry.add("services.application-service-url",
                () -> "http://127.0.0.1:" + APPLICATION_SERVICE.getAddress().getPort());
    }

    @AfterAll
    static void stopStub() {
        APPLICATION_SERVICE.stop(0);
    }

    @Test
    void uploadAnswersBeforeParsingAndParsedFieldsReachTheRecordInBackground() throws Exception {
        String hr = token(HR_ID, "hr@company.com", "HR");
        String candidateId = createCandidate(hr, "bg.parse@example.com");
        byte[] pdf = new ClassPathResource("cv/Alice_Smith_CV.pdf").getContentAsByteArray();

        long start = System.nanoTime();
        String upload = mockMvc.perform(multipart("/api/candidates/{id}/cv", candidateId)
                        .file(new MockMultipartFile("file", "alice.pdf", "application/pdf", pdf))
                        .header("Authorization", "Bearer " + hr)
                        .accept(JSON_V1))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.document.parseStatus").value("PENDING"))
                .andReturn().getResponse().getContentAsString();
        long ackMs = (System.nanoTime() - start) / 1_000_000;
        String documentId = objectMapper.readTree(upload).at("/document/id").asText();

        JsonNode record = null;
        long deadline = System.currentTimeMillis() + 30_000;
        while (System.currentTimeMillis() < deadline) {
            record = getCandidate(hr, candidateId);
            if ("PARSED".equals(record.at("/documents/0/parseStatus").asText())) {
                break;
            }
            Thread.sleep(100);
        }
        long parsedMs = (System.nanoTime() - start) / 1_000_000;
        // One more read: the poll above may have loaded the tags just before the worker committed.
        record = getCandidate(hr, candidateId);
        System.out.println("QAS-06 single upload ackMs=" + ackMs + " parsedOnRecordMs=" + parsedMs);

        assertThat(record).isNotNull();
        assertThat(record.at("/documents/0/id").asText()).isEqualTo(documentId);
        assertThat(record.at("/documents/0/parseStatus").asText()).isEqualTo("PARSED");
        assertThat(record.get("tags").toString()).contains("java");
        assertThat(parsedMs).isLessThan(30_000);
    }

    @Test
    void interviewerIsRefusedEverywhereUnlessApplicationServiceReportsAnAssignment() throws Exception {
        String hr = token(HR_ID, "hr@company.com", "HR");
        String interviewer = token(INTERVIEWER_ID, "interviewer@company.com", "INTERVIEWER");
        String candidateId = createCandidate(hr, "qas03.visibility@example.com");

        // QAS-03: list, profile and CV routes refuse an interviewer with no assignment, with no data.
        ASSIGNED_ITEMS.set("{\"items\":[]}");
        int refused = 0;
        int attempts = 0;
        for (String path : new String[]{"/api/candidates", "/api/candidates/" + candidateId,
                "/api/candidates/" + candidateId + "/documents/00000000-0000-4000-8000-000000000000"}) {
            attempts++;
            String body = mockMvc.perform(get(path).header("Authorization", "Bearer " + interviewer).accept(JSON_V1))
                    .andExpect(status().isForbidden())
                    .andReturn().getResponse().getContentAsString();
            assertThat(body).doesNotContain("qas03.visibility@example.com");
            refused++;
        }
        System.out.println("QAS-03 candidate-service refused=" + refused + "/" + attempts);

        // With an assignment reported by application-service, the same profile request succeeds.
        ASSIGNED_ITEMS.set("{\"items\":[{\"candidateId\":\"" + candidateId + "\"}]}");
        mockMvc.perform(get("/api/candidates/{id}", candidateId)
                        .header("Authorization", "Bearer " + interviewer).accept(JSON_V1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("qas03.visibility@example.com"));
    }

    private String createCandidate(String token, String email) throws Exception {
        String body = mockMvc.perform(post("/api/candidates")
                        .header("Authorization", "Bearer " + token)
                        .contentType(JSON_V1).accept(JSON_V1)
                        .content("{\"firstName\":\"Test\",\"lastName\":\"Person\",\"email\":\"" + email + "\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body).get("id").asText();
    }

    private JsonNode getCandidate(String token, String id) throws Exception {
        String body = mockMvc.perform(get("/api/candidates/{id}", id)
                        .header("Authorization", "Bearer " + token).accept(JSON_V1))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body);
    }

    private static HttpServer startApplicationServiceStub() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api/applications", exchange -> {
                byte[] bytes = ASSIGNED_ITEMS.get().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(bytes);
                }
            });
            server.start();
            return server;
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String token(String subject, String email, String role) {
        Instant now = Instant.now();
        return Jwts.builder()
                .subject(subject)
                .claim("email", email)
                .claim("role", role)
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(600)))
                .signWith(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8)))
                .compact();
    }
}
