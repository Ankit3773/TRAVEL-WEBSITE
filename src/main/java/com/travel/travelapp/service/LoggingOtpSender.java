package com.travel.travelapp.service;

import com.travel.travelapp.entity.OtpChannel;
import java.time.Duration;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

/**
 * Local development only: writes the login code to the log instead of emailing it.
 * Active only with the {@code local} profile and {@code app.mail.enabled=false};
 * refuses to start if the {@code prod} profile is also active.
 */
@Component
@Primary
@Profile("local")
@ConditionalOnProperty(name = "app.mail.enabled", havingValue = "false", matchIfMissing = true)
@Slf4j
public class LoggingOtpSender implements OtpSender {

    public LoggingOtpSender(Environment environment) {
        if (environment.acceptsProfiles(Profiles.of("prod"))) {
            throw new IllegalStateException("LoggingOtpSender must never run with the prod profile");
        }
        log.warn("LoggingOtpSender is active: login codes are written to this log (local profile only)");
    }

    @Override
    public void send(OtpChannel channel, String destination, String code, Duration validFor) {
        log.warn("[LOCAL ONLY] Login code for {}: {} (valid {} min)", destination, code, validFor.toMinutes());
    }
}
