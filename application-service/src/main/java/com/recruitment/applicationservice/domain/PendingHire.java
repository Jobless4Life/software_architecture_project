package com.recruitment.applicationservice.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

/**
 * A hire that was requested but is not finished in both services yet (ADR-012). The row is committed
 * before candidate-service is called, so a crash between the two commits leaves a trace to finish from.
 */
@Entity
@Table(name = "pending_hires")
public class PendingHire {

    @Id
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "application_id", nullable = false, updatable = false, length = 36)
    private UUID applicationId;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "requested_by_user_id", nullable = false, length = 36)
    private UUID requestedByUserId;

    @Column(length = 1000)
    private String note;

    /** Until this time one request or recovery run is working on the hire and others leave it alone. */
    @Column(name = "claimed_until", nullable = false)
    private Instant claimedUntil;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected PendingHire() {
    }

    public PendingHire(UUID applicationId) {
        this.applicationId = applicationId;
    }

    @PrePersist
    void onCreate() {
        createdAt = Instant.now();
    }

    public UUID getApplicationId() {
        return applicationId;
    }

    public UUID getRequestedByUserId() {
        return requestedByUserId;
    }

    public void setRequestedByUserId(UUID requestedByUserId) {
        this.requestedByUserId = requestedByUserId;
    }

    public String getNote() {
        return note;
    }

    public void setNote(String note) {
        this.note = note;
    }

    public Instant getClaimedUntil() {
        return claimedUntil;
    }

    public void setClaimedUntil(Instant claimedUntil) {
        this.claimedUntil = claimedUntil;
    }
}
