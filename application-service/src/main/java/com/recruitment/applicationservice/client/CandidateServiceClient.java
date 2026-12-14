package com.recruitment.applicationservice.client;

import com.recruitment.applicationservice.exception.BadRequestException;
import com.recruitment.applicationservice.exception.ConflictException;
import com.recruitment.applicationservice.exception.HireNotConfirmedException;
import com.recruitment.applicationservice.exception.ServiceUnavailableException;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.RestClientException;

import java.net.ConnectException;
import java.net.http.HttpConnectTimeoutException;
import java.util.Map;
import java.util.UUID;

@Component
public class CandidateServiceClient {

    private final CandidateApi candidateApi;

    public CandidateServiceClient(CandidateApi candidateApi) {
        this.candidateApi = candidateApi;
    }

    public void requireCandidateExists(UUID candidateId, String authorization) {
        if (authorization == null || authorization.isBlank()) {
            throw new BadRequestException("Authorization header is required");
        }
        try {
            candidateApi.getCandidate(candidateId, authorization);
        } catch (HttpClientErrorException.NotFound ex) {
            throw new BadRequestException("Candidate not found: " + candidateId);
        } catch (HttpClientErrorException.BadRequest ex) {
            throw new BadRequestException(clientMessage(ex, "Invalid candidate request"));
        } catch (HttpClientErrorException.Conflict ex) {
            throw new ConflictException(clientMessage(ex, "Candidate conflict"));
        } catch (HttpClientErrorException.Unauthorized | HttpClientErrorException.Forbidden ex) {
            throw new ServiceUnavailableException("Candidate service rejected authentication");
        } catch (HttpClientErrorException | HttpServerErrorException ex) {
            throw new ServiceUnavailableException("Candidate service rejected the request");
        } catch (RestClientException ex) {
            throw new ServiceUnavailableException("Candidate service is unavailable");
        }
    }

    public void markHired(UUID candidateId, String authorization) {
        if (authorization == null || authorization.isBlank()) {
            throw new BadRequestException("Authorization header is required");
        }
        try {
            candidateApi.updateCandidate(candidateId, authorization, Map.of("talentStatus", "HIRED"));
        } catch (HttpClientErrorException.NotFound ex) {
            throw new BadRequestException("Candidate not found: " + candidateId);
        } catch (HttpClientErrorException.BadRequest ex) {
            throw new BadRequestException(clientMessage(ex, "Invalid hire update"));
        } catch (HttpClientErrorException.Conflict ex) {
            throw new ConflictException(clientMessage(ex, "Candidate conflict"));
        } catch (HttpClientErrorException.Unauthorized | HttpClientErrorException.Forbidden ex) {
            throw new ServiceUnavailableException("Candidate service rejected authentication");
        } catch (HttpClientErrorException | HttpServerErrorException ex) {
            throw new ServiceUnavailableException("Candidate service rejected the hire update");
        } catch (RestClientException ex) {
            if (neverConnected(ex)) {
                throw new ServiceUnavailableException("Candidate service is unavailable");
            }
            throw new HireNotConfirmedException(
                    "Candidate service did not confirm the hire in time. It will be finished automatically");
        }
    }

    /** True when the request was never sent, so candidate-service cannot have saved anything. */
    private static boolean neverConnected(RestClientException ex) {
        for (Throwable cause = ex.getCause(); cause != null; cause = cause.getCause()) {
            if (cause instanceof ConnectException || cause instanceof HttpConnectTimeoutException) {
                return true;
            }
        }
        return false;
    }

    private static String clientMessage(HttpClientErrorException ex, String fallback) {
        String body = ex.getResponseBodyAsString();
        if (body != null && body.contains("\"message\"")) {
            int start = body.indexOf("\"message\"");
            int colon = body.indexOf(':', start);
            int firstQuote = body.indexOf('"', colon + 1);
            int secondQuote = body.indexOf('"', firstQuote + 1);
            if (firstQuote >= 0 && secondQuote > firstQuote) {
                return body.substring(firstQuote + 1, secondQuote);
            }
        }
        return fallback;
    }
}
