package com.recruitment.authservice.dto;

import java.util.List;

public record LoginAttemptListResponse(List<LoginAttemptResponse> items) {
}
