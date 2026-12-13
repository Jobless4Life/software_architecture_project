package com.recruitment.candidateservice.service;

import java.util.UUID;

/** Published inside the upload transaction; the parse worker picks it up after commit (ADR-011). */
public record CvStoredEvent(UUID documentId, String storagePath, String kind) {
}
