package com.travel.travelapp.dto;

import java.util.UUID;

public record OtpRequestResponse(
        UUID challengeId,
        String maskedDestination,
        long expiresInSeconds,
        long resendAfterSeconds) {
}
