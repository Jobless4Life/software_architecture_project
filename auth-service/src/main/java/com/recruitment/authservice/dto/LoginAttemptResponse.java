package com.recruitment.authservice.dto;

import java.time.Instant;

public record LoginAttemptResponse(String email, Instant attemptedAt) {
}
