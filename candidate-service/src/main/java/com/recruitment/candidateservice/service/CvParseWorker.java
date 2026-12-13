package com.recruitment.candidateservice.service;

import com.recruitment.candidateservice.dto.ParsedCvData;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Parses a stored CV after the upload response has been sent (QAS-06, ADR-011).
 * Runs on the bounded "cvParseExecutor" pool, so a burst of uploads queues parsing work
 * instead of holding request threads.
 */
@Component
public class CvParseWorker {

    private static final Logger log = LoggerFactory.getLogger(CvParseWorker.class);

    private final FileStorageService fileStorageService;
    private final CvParseService cvParseService;
    private final CandidateService candidateService;

    public CvParseWorker(
            FileStorageService fileStorageService,
            CvParseService cvParseService,
            CandidateService candidateService
    ) {
        this.fileStorageService = fileStorageService;
        this.cvParseService = cvParseService;
        this.candidateService = candidateService;
    }

    @Async("cvParseExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onCvStored(CvStoredEvent event) {
        ParsedCvData parsed;
        try {
            byte[] bytes = fileStorageService.readBytes(event.storagePath());
            parsed = cvParseService.parseBytes(bytes, event.kind());
        } catch (RuntimeException ex) {
            log.warn("CV parse failed for document {}: {}", event.documentId(), ex.getMessage());
            candidateService.markParseFailed(event.documentId());
            return;
        }
        try {
            candidateService.applyParsedCv(event.documentId(), parsed);
        } catch (RuntimeException first) {
            // Two parses for the same candidate can race on the candidate_tags row. Retry once.
            try {
                candidateService.applyParsedCv(event.documentId(), parsed);
            } catch (RuntimeException ex) {
                log.warn("Could not apply parsed CV {}: {}", event.documentId(), ex.getMessage());
                candidateService.markParseFailed(event.documentId());
            }
        }
    }
}
