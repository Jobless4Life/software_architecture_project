package com.recruitment.candidateservice.domain;

/** Where a stored CV is in background parsing (ADR-011). */
public enum ParseStatus {
    PENDING,
    PARSED,
    FAILED
}
