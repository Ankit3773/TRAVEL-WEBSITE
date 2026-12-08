package com.travel.travelapp.service;

import com.travel.travelapp.entity.OtpChannel;
import java.time.Duration;

/**
 * Delivers a login code. Implementations send synchronously and throw
 * {@link com.travel.travelapp.exception.OtpDeliveryException} on failure.
 * They must never log the code (the local-only LoggingOtpSender is the one exception).
 */
public interface OtpSender {

    void send(OtpChannel channel, String destination, String code, Duration validFor);
}
