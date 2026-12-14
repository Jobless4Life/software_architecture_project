package com.recruitment.applicationservice.security;

import com.recruitment.applicationservice.config.JwtProperties;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;

/**
 * Issues a one-minute token for finishing a hire after the user's request is gone. The user's own token
 * is never stored. All services verify tokens with the same secret (ADR-003), so candidate-service accepts it.
 */
@Component
public class ServiceTokenIssuer {

    private static final long LIFETIME_SECONDS = 60;

    private final SecretKey secretKey;

    public ServiceTokenIssuer(JwtProperties jwtProperties) {
        this.secretKey = Keys.hmacShaKeyFor(jwtProperties.getSecret().getBytes(StandardCharsets.UTF_8));
    }

    public String authorizationOnBehalfOf(UUID userId) {
        Instant now = Instant.now();
        return "Bearer " + Jwts.builder()
                .subject(userId.toString())
                .claim("email", "application-service")
                .claim("role", "HR")
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(LIFETIME_SECONDS)))
                .signWith(secretKey)
                .compact();
    }
}
