package com.recruitment.applicationservice;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.recruitment.applicationservice.repository.ApplicationAssignmentRepository;
import com.recruitment.applicationservice.repository.ApplicationRepository;
import com.recruitment.applicationservice.repository.ApplicationStageEventRepository;
import com.sun.net.httpserver.HttpServer;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Integration test across service boundaries. application-service runs for real (security filter,
 * controllers, hiring use cases, pipeline policy, HTTP clients with their timeouts, JPA and a database).
 * auth-service and candidate-service are replaced by small real HTTP servers whose answers each test
 * chooses, so the fail-closed rules of ADR-002 and ADR-009 are exercised over a real socket.
 */
@SpringBootTest
@AutoConfigureMockMvc
class CrossServiceIntegrationTest {

    private static final MediaType JSON_V1 = MediaType.parseMediaType("application/json;version=1.0");
    private static final String SECRET = "change-this-to-a-long-random-secret-key-for-production";
    private static final String HR_ID = "10000000-0000-4000-8000-000000000002";
    private static final String INTERVIEWER_ID = "10000000-0000-4000-8000-000000000003";
    private static final String OTHER_INTERVIEWER_ID = "10000000-0000-4000-8000-000000000009";

    private static final StubReply CANDIDATE_REPLY = new StubReply();
    private static final StubReply AUTH_REPLY = new StubReply();
    private static final AtomicInteger CANDIDATE_PATCHES = new AtomicInteger();
    private static final HttpServer CANDIDATE_SERVICE = stub("/api/candidates", CANDIDATE_REPLY, CANDIDATE_PATCHES);
    private static final HttpServer AUTH_SERVICE = stub("/api/auth", AUTH_REPLY, new AtomicInteger());

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ApplicationRepository applicationRepository;
    @Autowired
    private ApplicationStageEventRepository stageEventRepository;
    @Autowired
    private ApplicationAssignmentRepository assignmentRepository;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final String hr = token(HR_ID, "hr@company.com", "HR");

    @DynamicPropertySource
    static void serviceUrls(DynamicPropertyRegistry registry) {
        registry.add("services.candidate-service-url", () -> url(CANDIDATE_SERVICE));
        registry.add("services.auth-service-url", () -> url(AUTH_SERVICE));
    }

    @AfterAll
    static void stopStubs() {
        CANDIDATE_SERVICE.stop(0);
        AUTH_SERVICE.stop(0);
    }

    @BeforeEach
    void healthyPeers() {
        CANDIDATE_REPLY.set(200, "{}", 0);
        AUTH_REPLY.set(200, interviewerJson(INTERVIEWER_ID, "ACTIVE"), 0);
        CANDIDATE_PATCHES.set(0);
    }

    @Test
    void createApplicationConfirmsTheCandidateAndFailsClosed() throws Exception {
        String jobId = publishedJob();

        // Candidate exists: 201 and the initial APPLIED event.
        String created = perform(post("/api/applications"), json(jobId, UUID.randomUUID().toString()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.currentStage").value("APPLIED"))
                .andReturn().getResponse().getContentAsString();
        UUID applicationId = UUID.fromString(objectMapper.readTree(created).get("id").asText());
        assertThat(stageEventRepository.findByApplicationIdOrderByCreatedAtAsc(applicationId)).hasSize(1);

        long before = applicationRepository.count();
        // QAS-04: candidate-service says 404 -> 400, nothing saved.
        CANDIDATE_REPLY.set(404, "{\"message\":\"Candidate not found\"}", 0);
        perform(post("/api/applications"), json(jobId, UUID.randomUUID().toString()))
                .andExpect(status().isBadRequest());
        // ADR-002: candidate-service fails -> 502, nothing saved.
        CANDIDATE_REPLY.set(500, "{\"message\":\"boom\"}", 0);
        perform(post("/api/applications"), json(jobId, UUID.randomUUID().toString()))
                .andExpect(status().isBadGateway());
        // ADR-009: candidate-service stalls longer than the timeout -> 502 inside 2 s, nothing saved.
        CANDIDATE_REPLY.set(200, "{}", 4_000);
        long start = System.nanoTime();
        perform(post("/api/applications"), json(jobId, UUID.randomUUID().toString()))
                .andExpect(status().isBadGateway());
        long stalledMs = (System.nanoTime() - start) / 1_000_000;
        System.out.println("QAS-07 create-application against stalled candidate-service ms=" + stalledMs);
        assertThat(stalledMs).isLessThan(2_000);
        assertThat(applicationRepository.count()).isEqualTo(before);
    }

    @Test
    void hireIsRolledBackWhenCandidateServiceRejectsTheUpdate() throws Exception {
        String applicationId = applicationAt("OFFER");
        int eventsBefore = stageEventRepository.findByApplicationIdOrderByCreatedAtAsc(UUID.fromString(applicationId)).size();

        CANDIDATE_REPLY.set(503, "{\"message\":\"down\"}", 0);
        perform(post("/api/applications/{id}/stage-changes", applicationId), "{\"toStage\":\"HIRED\"}")
                .andExpect(status().isBadGateway());

        assertThat(CANDIDATE_PATCHES.get()).isEqualTo(1);
        assertThat(applicationRepository.findById(UUID.fromString(applicationId)).orElseThrow().getCurrentStage().name())
                .isEqualTo("OFFER");
        assertThat(stageEventRepository.findByApplicationIdOrderByCreatedAtAsc(UUID.fromString(applicationId)))
                .hasSize(eventsBefore);

        CANDIDATE_REPLY.set(200, "{}", 0);
        perform(post("/api/applications/{id}/stage-changes", applicationId), "{\"toStage\":\"HIRED\"}")
                .andExpect(status().isCreated());
        assertThat(applicationRepository.findById(UUID.fromString(applicationId)).orElseThrow().getCurrentStage().name())
                .isEqualTo("HIRED");
    }

    @Test
    void assignmentNeedsAnActiveInterviewerFromAuthService() throws Exception {
        String applicationId = applicationAt("SCREENING");
        long before = assignmentRepository.count();

        AUTH_REPLY.set(200, interviewerJson(INTERVIEWER_ID, "DISABLED"), 0);
        perform(post("/api/applications/{id}/assignments", applicationId), assignment(INTERVIEWER_ID))
                .andExpect(status().isBadRequest());
        AUTH_REPLY.set(404, "{\"message\":\"User not found\"}", 0);
        perform(post("/api/applications/{id}/assignments", applicationId), assignment(INTERVIEWER_ID))
                .andExpect(status().isBadRequest());
        assertThat(assignmentRepository.count()).isEqualTo(before);

        AUTH_REPLY.set(200, interviewerJson(INTERVIEWER_ID, "ACTIVE"), 0);
        perform(post("/api/applications/{id}/assignments", applicationId), assignment(INTERVIEWER_ID))
                .andExpect(status().isCreated());
    }

    @Test
    void unassignedInterviewerIsRefusedOnEveryApplicationRoute() throws Exception {
        String applicationId = applicationAt("INTERVIEW");
        AUTH_REPLY.set(200, interviewerJson(INTERVIEWER_ID, "ACTIVE"), 0);
        perform(post("/api/applications/{id}/assignments", applicationId), assignment(INTERVIEWER_ID))
                .andExpect(status().isCreated());
        String jobId = objectMapper.readTree(perform(get("/api/applications/{id}", applicationId), null)
                .andReturn().getResponse().getContentAsString()).get("jobId").asText();

        String outsider = token(OTHER_INTERVIEWER_ID, "other@company.com", "INTERVIEWER");
        String assigned = token(INTERVIEWER_ID, "interviewer@company.com", "INTERVIEWER");
        MockHttpServletRequestBuilder[] reads = {
                get("/api/applications/{id}", applicationId),
                get("/api/applications/{id}/stage-changes", applicationId),
                get("/api/applications/{id}/assignments", applicationId),
                get("/api/applications/{id}/evaluations", applicationId),
                get("/api/jobs/{id}", jobId),
        };
        int refused = 0;
        for (MockHttpServletRequestBuilder read : reads) {
            int code = mockMvc.perform(read.header("Authorization", "Bearer " + outsider).accept(JSON_V1))
                    .andReturn().getResponse().getStatus();
            if (code == 403) {
                refused++;
            }
        }
        int evaluate = mockMvc.perform(post("/api/applications/{id}/evaluations", applicationId)
                        .header("Authorization", "Bearer " + outsider)
                        .contentType(JSON_V1).accept(JSON_V1)
                        .content("{\"score\":5,\"feedback\":\"not mine\"}"))
                .andReturn().getResponse().getStatus();
        if (evaluate == 403) {
            refused++;
        }
        String list = mockMvc.perform(get("/api/applications").header("Authorization", "Bearer " + outsider).accept(JSON_V1))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        System.out.println("QAS-03 application-service refused=" + refused + "/" + (reads.length + 1));
        assertThat(refused).isEqualTo(reads.length + 1);
        assertThat(objectMapper.readTree(list).get("items")).isEmpty();

        // The assigned interviewer reaches the same routes.
        for (MockHttpServletRequestBuilder read : new MockHttpServletRequestBuilder[]{
                get("/api/applications/{id}", applicationId), get("/api/jobs/{id}", jobId)}) {
            mockMvc.perform(read.header("Authorization", "Bearer " + assigned).accept(JSON_V1))
                    .andExpect(status().isOk());
        }
        mockMvc.perform(post("/api/applications/{id}/evaluations", applicationId)
                        .header("Authorization", "Bearer " + assigned)
                        .contentType(JSON_V1).accept(JSON_V1)
                        .content("{\"score\":4,\"feedback\":\"good\"}"))
                .andExpect(status().isCreated());
    }

    // ---- helpers -------------------------------------------------------------------------------

    private String publishedJob() throws Exception {
        String job = perform(post("/api/jobs"),
                "{\"title\":\"Integration Engineer\",\"employmentType\":\"FULL_TIME\"}")
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String jobId = objectMapper.readTree(job).get("id").asText();
        perform(post("/api/jobs/{id}/publish", jobId), null).andExpect(status().isOk());
        return jobId;
    }

    private String applicationAt(String stage) throws Exception {
        String body = perform(post("/api/applications"), json(publishedJob(), UUID.randomUUID().toString()))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String id = objectMapper.readTree(body).get("id").asText();
        perform(post("/api/applications/{id}/stage-changes", id), "{\"toStage\":\"" + stage + "\"}")
                .andExpect(status().isCreated());
        return id;
    }

    private org.springframework.test.web.servlet.ResultActions perform(MockHttpServletRequestBuilder request, String body)
            throws Exception {
        request.header("Authorization", "Bearer " + hr).accept(JSON_V1);
        if (body != null) {
            request.contentType(JSON_V1).content(body);
        }
        return mockMvc.perform(request);
    }

    private static String json(String jobId, String candidateId) {
        return "{\"jobId\":\"" + jobId + "\",\"candidateId\":\"" + candidateId + "\"}";
    }

    private static String assignment(String userId) {
        return "{\"userId\":\"" + userId + "\",\"assignmentRole\":\"INTERVIEWER\"}";
    }

    private static String interviewerJson(String id, String status) {
        return "{\"id\":\"" + id + "\",\"email\":\"interviewer@company.com\",\"role\":\"INTERVIEWER\",\"accountStatus\":\""
                + status + "\"}";
    }

    private static String url(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort();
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

    /** The status, body and delay a stub server answers with. */
    private static final class StubReply {
        private final AtomicReference<Object[]> reply = new AtomicReference<>(new Object[]{200, "{}", 0L});

        void set(int status, String body, long delayMs) {
            reply.set(new Object[]{status, body, delayMs});
        }

        Object[] get() {
            return reply.get();
        }
    }

    private static HttpServer stub(String path, StubReply reply, AtomicInteger patches) {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
            server.createContext(path, exchange -> {
                if ("PATCH".equals(exchange.getRequestMethod())) {
                    patches.incrementAndGet();
                }
                Object[] r = reply.get();
                try {
                    Thread.sleep(((Number) r[2]).longValue());
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
                byte[] bytes = ((String) r[1]).getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                try {
                    exchange.sendResponseHeaders((Integer) r[0], bytes.length);
                    try (OutputStream out = exchange.getResponseBody()) {
                        out.write(bytes);
                    }
                } catch (IOException ignored) {
                    // The caller timed out and closed the connection, which is the point of the stall test.
                }
            });
            server.start();
            return server;
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
