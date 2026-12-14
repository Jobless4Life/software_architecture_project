package com.recruitment.applicationservice.config;

import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

class OutboundHttpTimeoutTest {

    @Test
    void stalledDependencyFailsInsideTwoSeconds() throws IOException {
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

            RestClient client = RestClient.builder()
                    .baseUrl("http://127.0.0.1:" + server.getLocalPort())
                    .requestFactory(OutboundHttp.requestFactory())
                    .build();

            AtomicLong elapsedMs = new AtomicLong();
            assertTimeoutPreemptively(Duration.ofSeconds(3), () -> {
                long start = System.nanoTime();
                assertThatThrownBy(() -> client.get().uri("/api/candidates/{id}", "00000000-0000-4000-8000-000000000099")
                        .retrieve()
                        .toBodilessEntity())
                        .isInstanceOf(RestClientException.class);
                elapsedMs.set((System.nanoTime() - start) / 1_000_000);
            });

            System.out.println("QAS-07 application-service stalledCallMs=" + elapsedMs.get());
            assertThat(elapsedMs.get()).isLessThan(2_000);
        }
    }

    @Test
    void closedPortFailsInsideTwoSeconds() throws IOException {
        int port;
        try (ServerSocket server = new ServerSocket(0)) {
            port = server.getLocalPort();
        }

        RestClient client = RestClient.builder()
                .baseUrl("http://127.0.0.1:" + port)
                .requestFactory(OutboundHttp.requestFactory())
                .build();

        long start = System.nanoTime();
        assertThatThrownBy(() -> client.get().uri("/api/candidates/x").retrieve().toBodilessEntity())
                .isInstanceOf(RestClientException.class);
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;
        System.out.println("QAS-07 application-service closedPortMs=" + elapsedMs);
        assertThat(elapsedMs).isLessThan(2_000);
    }
}
