package com.recruitment.applicationservice.service;

import com.recruitment.applicationservice.client.CandidateServiceClient;
import com.recruitment.applicationservice.domain.Application;
import com.recruitment.applicationservice.domain.ApplicationStageEvent;
import com.recruitment.applicationservice.domain.PendingHire;
import com.recruitment.applicationservice.domain.PipelineStage;
import com.recruitment.applicationservice.domain.PipelineTransitions;
import com.recruitment.applicationservice.dto.StageEventResponse;
import com.recruitment.applicationservice.exception.BadRequestException;
import com.recruitment.applicationservice.exception.ConflictException;
import com.recruitment.applicationservice.exception.HireNotConfirmedException;
import com.recruitment.applicationservice.exception.ResourceNotFoundException;
import com.recruitment.applicationservice.repository.ApplicationRepository;
import com.recruitment.applicationservice.repository.ApplicationStageEventRepository;
import com.recruitment.applicationservice.repository.PendingHireRepository;
import com.recruitment.applicationservice.security.ServiceTokenIssuer;
import com.recruitment.applicationservice.security.UserPrincipal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * A hire changes two databases, so it cannot be one transaction (ADR-012). It runs in three steps:
 * commit a pending hire, mark the candidate HIRED in candidate-service, then commit the HIRED stage and
 * remove the pending hire. If the service stops or gets no answer in between, the pending hire is still
 * there and {@link #finishPendingHires()} repeats the last two steps. Marking a candidate HIRED twice is harmless.
 *
 * <p>Every step locks the application row first, so a hire cannot race another stage change.
 */
@Service
public class HireService {

    private static final Logger log = LoggerFactory.getLogger(HireService.class);

    /** Longer than one call to candidate-service can take (connect and read timeout, ADR-009). */
    private static final Duration CLAIM = Duration.ofSeconds(10);

    private final ApplicationRepository applicationRepository;
    private final ApplicationStageEventRepository stageEventRepository;
    private final PendingHireRepository pendingHireRepository;
    private final CandidateServiceClient candidateServiceClient;
    private final ServiceTokenIssuer serviceTokenIssuer;
    private final TransactionTemplate transactions;

    public HireService(
            ApplicationRepository applicationRepository,
            ApplicationStageEventRepository stageEventRepository,
            PendingHireRepository pendingHireRepository,
            CandidateServiceClient candidateServiceClient,
            ServiceTokenIssuer serviceTokenIssuer,
            TransactionTemplate transactions
    ) {
        this.applicationRepository = applicationRepository;
        this.stageEventRepository = stageEventRepository;
        this.pendingHireRepository = pendingHireRepository;
        this.candidateServiceClient = candidateServiceClient;
        this.serviceTokenIssuer = serviceTokenIssuer;
        this.transactions = transactions;
    }

    public StageEventResponse hire(UUID applicationId, String note, UserPrincipal actor, String authorization) {
        Attempt attempt = transactions.execute(status -> begin(applicationId, note, actor));
        markHired(attempt, authorization);
        return transactions.execute(status -> complete(applicationId));
    }

    /** One failing hire must not stop the others, so each is handled by itself. */
    public void finishPendingHires() {
        for (UUID applicationId : pendingHireRepository.findUnclaimedApplicationIds(Instant.now())) {
            try {
                Attempt attempt = transactions.execute(status -> claim(applicationId));
                if (attempt == null) {
                    continue;
                }
                markHired(attempt, serviceTokenIssuer.authorizationOnBehalfOf(attempt.requestedByUserId()));
                transactions.execute(status -> complete(applicationId));
                log.info("Finished pending hire for application {}", applicationId);
            } catch (RuntimeException ex) {
                log.warn("Pending hire for application {} is not finished: {}", applicationId, ex.getMessage());
            }
        }
    }

    private Attempt begin(UUID applicationId, String note, UserPrincipal actor) {
        Application application = lock(applicationId);
        PipelineTransitions.requireAllowed(application.getCurrentStage(), PipelineStage.HIRED);

        PendingHire pending = pendingHireRepository.findById(applicationId).orElse(null);
        boolean first = pending == null;
        if (first) {
            pending = new PendingHire(applicationId);
        } else if (pending.getClaimedUntil().isAfter(Instant.now())) {
            throw new ConflictException("This hire is already being processed");
        }
        pending.setRequestedByUserId(actor.getId());
        pending.setNote(note == null || note.isBlank() ? null : note.trim());
        pending.setClaimedUntil(Instant.now().plus(CLAIM));
        pendingHireRepository.save(pending);
        return new Attempt(applicationId, application.getCandidateId(), actor.getId(), first);
    }

    /** Null when the hire was finished, dropped or claimed by someone else since it was listed. */
    private Attempt claim(UUID applicationId) {
        Application application = applicationRepository.findByIdForUpdate(applicationId).orElse(null);
        PendingHire pending = pendingHireRepository.findById(applicationId).orElse(null);
        if (application == null || pending == null || pending.getClaimedUntil().isAfter(Instant.now())) {
            return null;
        }
        pending.setClaimedUntil(Instant.now().plus(CLAIM));
        pendingHireRepository.save(pending);
        return new Attempt(applicationId, application.getCandidateId(), pending.getRequestedByUserId(), false);
    }

    private void markHired(Attempt attempt, String authorization) {
        try {
            candidateServiceClient.markHired(attempt.candidateId(), authorization);
        } catch (HireNotConfirmedException ex) {
            // candidate-service may have saved it: keep the pending hire and let recovery find out.
            transactions.executeWithoutResult(status -> release(attempt.applicationId()));
            throw ex;
        } catch (BadRequestException | ConflictException ex) {
            // Refused, for example because the candidate no longer exists: the hire cannot succeed later.
            transactions.executeWithoutResult(status -> drop(attempt.applicationId()));
            throw ex;
        } catch (RuntimeException ex) {
            // Nothing was saved by this call. Only an earlier attempt can have left something to finish.
            transactions.executeWithoutResult(status -> {
                if (attempt.first()) {
                    drop(attempt.applicationId());
                } else {
                    release(attempt.applicationId());
                }
            });
            throw ex;
        }
    }

    private StageEventResponse complete(UUID applicationId) {
        Application application = lock(applicationId);
        PendingHire pending = pendingHireRepository.findById(applicationId)
                .orElseThrow(() -> new ConflictException("This hire was already processed"));

        ApplicationStageEvent event = new ApplicationStageEvent();
        event.setApplication(application);
        event.setFromStage(application.getCurrentStage());
        event.setToStage(PipelineStage.HIRED);
        event.setChangedByUserId(pending.getRequestedByUserId());
        event.setNote(pending.getNote());
        application.setCurrentStage(PipelineStage.HIRED);
        applicationRepository.save(application);
        pendingHireRepository.delete(pending);
        return StageEventResponse.from(stageEventRepository.save(event));
    }

    private void release(UUID applicationId) {
        lock(applicationId);
        pendingHireRepository.findById(applicationId).ifPresent(pending -> {
            pending.setClaimedUntil(Instant.now());
            pendingHireRepository.save(pending);
        });
    }

    private void drop(UUID applicationId) {
        lock(applicationId);
        pendingHireRepository.findById(applicationId).ifPresent(pendingHireRepository::delete);
    }

    private Application lock(UUID applicationId) {
        return applicationRepository.findByIdForUpdate(applicationId)
                .orElseThrow(() -> new ResourceNotFoundException("Application not found: " + applicationId));
    }

    /** {@code first} is false when an earlier attempt for the same hire has an unknown result. */
    private record Attempt(UUID applicationId, UUID candidateId, UUID requestedByUserId, boolean first) {
    }
}
