package com.recruitment.applicationservice;

import com.recruitment.applicationservice.client.CandidateServiceClient;
import com.recruitment.applicationservice.domain.Application;
import com.recruitment.applicationservice.domain.ApplicationStageEvent;
import com.recruitment.applicationservice.domain.EmploymentType;
import com.recruitment.applicationservice.domain.Job;
import com.recruitment.applicationservice.domain.JobStatus;
import com.recruitment.applicationservice.domain.PendingHire;
import com.recruitment.applicationservice.domain.PipelineStage;
import com.recruitment.applicationservice.dto.StageChangeRequest;
import com.recruitment.applicationservice.exception.BadRequestException;
import com.recruitment.applicationservice.exception.ConflictException;
import com.recruitment.applicationservice.exception.HireNotConfirmedException;
import com.recruitment.applicationservice.exception.ServiceUnavailableException;
import com.recruitment.applicationservice.repository.ApplicationRepository;
import com.recruitment.applicationservice.repository.ApplicationStageEventRepository;
import com.recruitment.applicationservice.repository.JobRepository;
import com.recruitment.applicationservice.repository.PendingHireRepository;
import com.recruitment.applicationservice.security.JwtService;
import com.recruitment.applicationservice.security.UserPrincipal;
import com.recruitment.applicationservice.service.ApplicationTrackingService;
import com.recruitment.applicationservice.service.HireService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

/**
 * ADR-012: a hire ends up in both services or in neither, also when application-service stops between the
 * two commits. candidate-service is a small real HTTP server that remembers whether it saved HIRED. The
 * scheduled recovery is switched off, so each test decides when the service "comes back".
 */
@SpringBootTest(properties = "hiring.recovery-interval-ms=3600000")
class HireRecoveryIntegrationTest {

    private enum Mode { SAVE, SAVE_BUT_ANSWER_TOO_LATE, FAIL, NOT_FOUND }

    private static final UserPrincipal HR =
            new UserPrincipal(UUID.fromString("10000000-0000-4000-8000-000000000002"), "hr@company.com", "HR");

    private static volatile Mode mode;
    private static volatile boolean candidateHired;
    private static volatile String lastAuthorization;
    private static final HttpServer CANDIDATE_SERVICE = candidateService();

    @Autowired
    private ApplicationTrackingService trackingService;
    @Autowired
    private HireService hireService;
    @Autowired
    private JobRepository jobRepository;
    @Autowired
    private ApplicationRepository applicationRepository;
    @Autowired
    private ApplicationStageEventRepository stageEventRepository;
    @Autowired
    private PendingHireRepository pendingHireRepository;
    @Autowired
    private JwtService jwtService;
    @MockitoSpyBean
    private CandidateServiceClient candidateServiceClient;

    private UUID applicationId;

    @DynamicPropertySource
    static void candidateServiceUrl(DynamicPropertyRegistry registry) {
        registry.add("services.candidate-service-url",
                () -> "http://127.0.0.1:" + CANDIDATE_SERVICE.getAddress().getPort());
    }

    @AfterAll
    static void stopStub() {
        CANDIDATE_SERVICE.stop(0);
    }

    @BeforeEach
    void applicationAtOffer() {
        pendingHireRepository.deleteAll();
        mode = Mode.SAVE;
        candidateHired = false;
        lastAuthorization = null;

        Job job = new Job();
        job.setTitle("Recovery Engineer");
        job.setEmploymentType(EmploymentType.FULL_TIME);
        job.setJobStatus(JobStatus.PUBLISHED);
        job.setCreatedByUserId(HR.getId());
        Application application = new Application();
        application.setJob(jobRepository.save(job));
        application.setCandidateId(UUID.randomUUID());
        application.setCurrentStage(PipelineStage.OFFER);
        applicationId = applicationRepository.save(application).getId();
    }

    @Test
    void aNormalHireLeavesNothingPending() {
        hire();

        assertHiredOnceInBothServices();
        assertThat(lastAuthorization).isEqualTo("Bearer user-token");
    }

    @Test
    void aCrashAfterCandidateServiceSavedTheHireIsFinishedAfterRestart() {
        crashDuringHire(true);
        assertThat(candidateHired).isTrue();
        assertThat(stage()).isEqualTo(PipelineStage.OFFER);

        // The crashed request still holds its claim, so recovery leaves it alone until the claim ends.
        hireService.finishPendingHires();
        assertThat(stage()).isEqualTo(PipelineStage.OFFER);

        endClaim();
        hireService.finishPendingHires();
        assertHiredOnceInBothServices();
        String token = lastAuthorization.substring("Bearer ".length());
        assertThat(jwtService.parseUserId(token)).isEqualTo(HR.getId());
        assertThat(jwtService.parseRole(token)).isEqualTo("HR");
    }

    @Test
    void aCrashBeforeCandidateServiceWasCalledIsFinishedAfterRestart() {
        crashDuringHire(false);
        assertThat(candidateHired).isFalse();

        endClaim();
        hireService.finishPendingHires();
        assertHiredOnceInBothServices();
    }

    @Test
    void anAnswerThatComesTooLateIsFinishedByRecovery() {
        mode = Mode.SAVE_BUT_ANSWER_TOO_LATE;
        assertThatThrownBy(this::hire).isInstanceOf(HireNotConfirmedException.class);
        assertThat(candidateHired).isTrue();
        assertThat(stage()).isEqualTo(PipelineStage.OFFER);

        // Nobody may move or delete the application while the hire is open.
        assertThatThrownBy(() -> trackingService.changeStage(
                applicationId, new StageChangeRequest(PipelineStage.DISQUALIFIED, null), HR, "Bearer user-token"))
                .isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> trackingService.delete(applicationId)).isInstanceOf(ConflictException.class);

        mode = Mode.SAVE;
        hireService.finishPendingHires();
        assertHiredOnceInBothServices();
    }

    @Test
    void recoveryKeepsTheHireWhileCandidateServiceIsDown() {
        crashDuringHire(true);
        endClaim();
        mode = Mode.FAIL;

        hireService.finishPendingHires();
        assertThat(pendingHireRepository.existsById(applicationId)).isTrue();
        assertThat(stage()).isEqualTo(PipelineStage.OFFER);

        mode = Mode.SAVE;
        hireService.finishPendingHires();
        assertHiredOnceInBothServices();
    }

    @Test
    void aRefusedHireIsRolledBackCompletely() {
        mode = Mode.FAIL;
        assertThatThrownBy(this::hire).isInstanceOf(ServiceUnavailableException.class);
        assertNothingHired();

        mode = Mode.NOT_FOUND;
        assertThatThrownBy(this::hire).isInstanceOf(BadRequestException.class);
        assertNothingHired();
    }

    @Test
    void recoveryDropsTheHireWhenTheCandidateNoLongerExists() {
        crashDuringHire(false);
        endClaim();
        mode = Mode.NOT_FOUND;

        hireService.finishPendingHires();
        assertNothingHired();
    }

    // ---- helpers -------------------------------------------------------------------------------

    private void hire() {
        trackingService.changeStage(
                applicationId, new StageChangeRequest(PipelineStage.HIRED, "Offer accepted"), HR, "Bearer user-token");
    }

    /** An Error is not handled by the hire code, so the database is left exactly as a killed process leaves it. */
    private void crashDuringHire(boolean afterTheCall) {
        doAnswer(invocation -> {
            if (afterTheCall) {
                invocation.callRealMethod();
            }
            throw new SimulatedCrash();
        }).doCallRealMethod().when(candidateServiceClient).markHired(any(), any());
        assertThatThrownBy(this::hire).isInstanceOf(SimulatedCrash.class);
        assertThat(pendingHireRepository.existsById(applicationId)).isTrue();
    }

    private void endClaim() {
        PendingHire pending = pendingHireRepository.findById(applicationId).orElseThrow();
        pending.setClaimedUntil(Instant.now().minusSeconds(1));
        pendingHireRepository.save(pending);
    }

    private PipelineStage stage() {
        return applicationRepository.findById(applicationId).orElseThrow().getCurrentStage();
    }

    private void assertHiredOnceInBothServices() {
        assertThat(candidateHired).isTrue();
        assertThat(stage()).isEqualTo(PipelineStage.HIRED);
        assertThat(pendingHireRepository.count()).isZero();
        List<ApplicationStageEvent> events = stageEventRepository.findByApplicationIdOrderByCreatedAtAsc(applicationId);
        assertThat(events).hasSize(1);
        assertThat(events.getFirst().getFromStage()).isEqualTo(PipelineStage.OFFER);
        assertThat(events.getFirst().getToStage()).isEqualTo(PipelineStage.HIRED);
        assertThat(events.getFirst().getChangedByUserId()).isEqualTo(HR.getId());
        assertThat(events.getFirst().getNote()).isEqualTo("Offer accepted");
    }

    private void assertNothingHired() {
        assertThat(candidateHired).isFalse();
        assertThat(stage()).isEqualTo(PipelineStage.OFFER);
        assertThat(pendingHireRepository.count()).isZero();
        assertThat(stageEventRepository.findByApplicationIdOrderByCreatedAtAsc(applicationId)).isEmpty();
    }

    private static final class SimulatedCrash extends Error {
    }

    private static HttpServer candidateService() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(Executors.newCachedThreadPool());
            server.createContext("/api/candidates", exchange -> {
                lastAuthorization = exchange.getRequestHeaders().getFirst("Authorization");
                Mode current = mode;
                candidateHired |= current == Mode.SAVE || current == Mode.SAVE_BUT_ANSWER_TOO_LATE;
                if (current == Mode.SAVE_BUT_ANSWER_TOO_LATE) {
                    try {
                        Thread.sleep(3_000);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                }
                int status = current == Mode.FAIL ? 503 : current == Mode.NOT_FOUND ? 404 : 200;
                try (exchange) {
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                    exchange.sendResponseHeaders(status, 2);
                    exchange.getResponseBody().write("{}".getBytes());
                } catch (IOException ignored) {
                    // The caller gave up, which is the point of the late answer.
                }
            });
            server.start();
            return server;
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
