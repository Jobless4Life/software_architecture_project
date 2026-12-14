package com.recruitment.candidateservice;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.recruitment.candidateservice.repository.CandidateDocumentRepository;
import com.recruitment.candidateservice.service.CvFileRules;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class CvUploadIntegrationTest {

    private static final MediaType JSON_V1 = MediaType.parseMediaType("application/json;version=1.0");
    private static final String SECRET = "change-this-to-a-long-random-secret-key-for-production";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private CandidateDocumentRepository documentRepository;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void hrCreatesCandidateThenRejectedCvIsNeverStored() throws Exception {
        String token = hrToken();
        String body = mockMvc.perform(post("/api/candidates")
                        .header("Authorization", "Bearer " + token)
                        .contentType(JSON_V1)
                        .accept(JSON_V1)
                        .content("""
                                {"firstName":"Nora","lastName":"Adel","email":"nora.adel.qas01@example.com"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").exists())
                .andReturn()
                .getResponse()
                .getContentAsString();

        JsonNode created = objectMapper.readTree(body);
        UUID candidateId = UUID.fromString(created.get("id").asText());

        byte[] scriptRenamedAsPdf = "#!/bin/sh\necho not-a-cv\n".getBytes(StandardCharsets.UTF_8);
        long nonPdfMs = rejectUpload(token, candidateId, "malware.pdf", "application/pdf", scriptRenamedAsPdf);

        byte[] oversized = new byte[(5 * 1024 * 1024) + 1];
        oversized[0] = '%';
        oversized[1] = 'P';
        oversized[2] = 'D';
        oversized[3] = 'F';
        oversized[4] = '-';
        long oversizeMs = rejectUpload(token, candidateId, "huge.pdf", "application/pdf", oversized);

        System.out.println("QAS-01 nonPdfMs=" + nonPdfMs + " oversizeMs=" + oversizeMs);

        assertThat(nonPdfMs).isLessThan(1_000);
        assertThat(oversizeMs).isLessThan(1_000);
        assertThat(documentRepository.findByCandidateIdOrderByUploadedAtDesc(candidateId)).isEmpty();

        Path candidateDir = Path.of(System.getProperty("java.io.tmpdir"), "candidate-uploads-test", candidateId.toString());
        assertThat(Files.exists(candidateDir)).isFalse();
    }

    private long rejectUpload(String token, UUID candidateId, String filename, String contentType, byte[] bytes)
            throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", filename, contentType, bytes);
        long start = System.nanoTime();
        mockMvc.perform(multipart("/api/candidates/{id}/cv", candidateId)
                        .file(file)
                        .header("Authorization", "Bearer " + token)
                        .accept(JSON_V1))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(CvFileRules.REJECTED));
        return (System.nanoTime() - start) / 1_000_000;
    }

    private static String hrToken() {
        Instant now = Instant.now();
        return Jwts.builder()
                .subject("10000000-0000-4000-8000-000000000002")
                .claim("email", "hr@company.com")
                .claim("role", "HR")
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(600)))
                .signWith(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8)))
                .compact();
    }
}
