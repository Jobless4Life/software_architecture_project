package com.recruitment.applicationservice.service;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Finishes hires left open by a crash or an unanswered call: shortly after start-up, then at a fixed pace. */
@Component
public class PendingHireRecovery {

    private final HireService hireService;

    public PendingHireRecovery(HireService hireService) {
        this.hireService = hireService;
    }

    @Scheduled(
            initialDelayString = "${hiring.recovery-interval-ms:5000}",
            fixedDelayString = "${hiring.recovery-interval-ms:5000}"
    )
    public void run() {
        hireService.finishPendingHires();
    }
}
