package com.recruitment.candidateservice.client;

import com.recruitment.candidateservice.exception.ServiceUnavailableException;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

class ApplicationAssignmentClientTimeoutTest {

    @Test
    void stalledAssignmentCheckFailsClosedInsideTwoSeconds() throws IOException {
        try (ServerSocket server = new ServerSocket(0)) {
            Thread acceptor = new Thread(() -> {
                try {
                    server.accept();
                    Thread.sleep(15_000);
                } catch (Exception ignored) {
                    Thread.currentThread().interrupt();
                }
            });
            acceptor.setDaemon(true);
            acceptor.start();

            ApplicationAssignmentClient client =
                    new ApplicationAssignmentClient("http://127.0.0.1:" + server.getLocalPort());

            AtomicLong elapsedMs = new AtomicLong();
            assertTimeoutPreemptively(Duration.ofSeconds(3), () -> {
                long start = System.nanoTime();
                assertThatThrownBy(() -> client.requireAssigned(UUID.randomUUID(), "Bearer stalled"))
                        .isInstanceOf(ServiceUnavailableException.class)
                        .hasMessageContaining("unavailable");
                elapsedMs.set((System.nanoTime() - start) / 1_000_000);
            });

            System.out.println("QAS-07 candidate-service stalledCallMs=" + elapsedMs.get());
            assertThat(elapsedMs.get()).isLessThan(2_000);
        }
    }

    @Test
    void downApplicationServiceFailsClosedInsideTwoSeconds() throws IOException {
        int port;
        try (ServerSocket server = new ServerSocket(0)) {
            port = server.getLocalPort();
        }
        ApplicationAssignmentClient client = new ApplicationAssignmentClient("http://127.0.0.1:" + port);

        long start = System.nanoTime();
        assertThatThrownBy(() -> client.requireAssigned(UUID.randomUUID(), "Bearer down"))
                .isInstanceOf(ServiceUnavailableException.class);
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;
        System.out.println("QAS-07 candidate-service closedPortMs=" + elapsedMs);
        assertThat(elapsedMs).isLessThan(2_000);
    }
}
