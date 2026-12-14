package com.recruitment.applicationservice.config;

import org.springframework.http.client.JdkClientHttpRequestFactory;

import java.net.http.HttpClient;
import java.time.Duration;

public final class OutboundHttp {

    /** Below the 2-second fail-fast limit in QAS-07, so a stalled call still returns inside that limit. */
    public static final Duration TIMEOUT = Duration.ofMillis(1500);

    private OutboundHttp() {
    }

    /**
     * Built on java.net.http.HttpClient. The earlier HttpURLConnection-based factory cannot send PATCH,
     * which made every hire fail with 502; the cross-service integration test caught it (Milestone 3).
     */
    public static JdkClientHttpRequestFactory requestFactory() {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(TIMEOUT)
                .version(HttpClient.Version.HTTP_1_1)
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(TIMEOUT);
        return factory;
    }
}
