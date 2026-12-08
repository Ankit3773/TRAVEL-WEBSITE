package com.travel.travelapp.exception;

/** A wrong, expired or used login code. Mapped to 400 with an attemptsLeft field. */
public class OtpVerificationException extends RuntimeException {

    private final int attemptsLeft;

    public OtpVerificationException(String message, int attemptsLeft) {
        super(message);
        this.attemptsLeft = Math.max(0, attemptsLeft);
    }

    public int getAttemptsLeft() {
        return attemptsLeft;
    }
}
