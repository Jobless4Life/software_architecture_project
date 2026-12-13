package com.recruitment.candidateservice.client;

import com.recruitment.candidateservice.config.OutboundHttp;
import com.recruitment.candidateservice.exception.ServiceUnavailableException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@Component
public class ApplicationAssignmentClient {

    private final RestClient restClient;

    public ApplicationAssignmentClient(@Value("${services.application-service-url}") String baseUrl) {
        this.restClient = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(OutboundHttp.requestFactory())
                .build();
    }

    public void requireAssigned(UUID candidateId, String authorization) {
        if (authorization == null || authorization.isBlank()) {
            throw new AccessDeniedException("Not assigned to this candidate");
        }
        try {
            ApplicationList body = restClient.get()
                    .uri("/api/applications?candidateId={id}", candidateId)
                    .header("Authorization", authorization)
                    .accept(MediaType.parseMediaType("application/json;version=1.0"))
                    .retrieve()
                    .body(ApplicationList.class);
            if (body == null || body.items() == null || body.items().isEmpty()) {
                throw new AccessDeniedException("Not assigned to this candidate");
            }
        } catch (AccessDeniedException ex) {
            throw ex;
        } catch (RestClientException ex) {
            throw new ServiceUnavailableException("Application service is unavailable");
        }
    }

    private record ApplicationList(List<Map<String, Object>> items) {
    }
}
