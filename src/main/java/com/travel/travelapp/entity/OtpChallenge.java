package com.travel.travelapp.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;

/**
 * One login-code challenge. The code itself is never stored: only
 * HMAC-SHA256(pepper, id + code), so a database leak does not reveal live codes.
 */
@Getter
@Setter
@Entity
@Table(name = "auth_otp_challenges",
        indexes = @Index(name = "idx_otp_destination_created", columnList = "destination, created_at"))
public class OtpChallenge {

    /** Assigned in code before saving, because the hash is computed over it. */
    @Id
    private UUID id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private OtpChannel channel;

    /** Normalised email (lower case) or +91XXXXXXXXXX. */
    @Column(nullable = false, length = 120)
    private String destination;

    /** Hex HMAC-SHA256, 64 characters. */
    @Column(name = "code_hash", nullable = false, length = 64)
    private String codeHash;

    @Column(nullable = false)
    private int attempts;

    @Column(name = "max_attempts", nullable = false)
    private int maxAttempts;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "resend_available_at", nullable = false)
    private Instant resendAvailableAt;

    /** Set when the code is used, or when a newer challenge for the same destination replaces this one. */
    @Column(name = "consumed_at")
    private Instant consumedAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "request_ip", length = 45)
    private String requestIp;

    public boolean isUsable(Instant now) {
        return consumedAt == null && now.isBefore(expiresAt) && attempts < maxAttempts;
    }
}
