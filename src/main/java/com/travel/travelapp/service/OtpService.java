package com.travel.travelapp.service;

import com.travel.travelapp.dto.OtpRequestResponse;
import com.travel.travelapp.entity.OtpChallenge;
import com.travel.travelapp.entity.OtpChannel;
import com.travel.travelapp.exception.BadRequestException;
import com.travel.travelapp.exception.OtpDeliveryException;
import com.travel.travelapp.exception.OtpVerificationException;
import com.travel.travelapp.repository.OtpChallengeRepository;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * Issues and checks one-time login codes. Only HMAC-SHA256(pepper, challengeId + code) is stored.
 * Requesting a code never reads the users table, so the response is the same whether or not
 * an account exists for the destination.
 */
@Service
@Slf4j
public class OtpService {

    static final Duration CODE_TTL = Duration.ofMinutes(5);
    static final int MAX_ATTEMPTS = 5;
    static final String EXPIRED_MESSAGE = "Code expired, request a new one";
    static final String INVALID_EMAIL_MESSAGE = "Please enter a valid email address";
    static final String INVALID_MOBILE_MESSAGE = "Please enter a valid mobile number";
    static final String SMS_DISABLED_MESSAGE = "Mobile login is coming soon";

    static final int MIN_PROD_PEPPER_BYTES = 32;

    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final int MAX_EMAIL_LENGTH = 120;
    /** The HTML5 type=email rule, plus a required dot in the domain. */
    private static final Pattern EMAIL = Pattern.compile(
            "^[a-z0-9.!#$%&'*+/=?^_`{|}~-]+@[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+$");
    private static final Pattern INDIAN_MOBILE = Pattern.compile("^[6-9]\\d{9}$");

    private final OtpChallengeRepository repository;
    private final OtpSender sender;
    private final TurnstileVerifier turnstileVerifier;
    private final AuthRateLimiter rateLimiter;
    private final Clock clock;
    private final boolean smsEnabled;
    private final byte[] pepper;
    private final SecureRandom random = new SecureRandom();

    public OtpService(OtpChallengeRepository repository,
                      OtpSender sender,
                      TurnstileVerifier turnstileVerifier,
                      AuthRateLimiter rateLimiter,
                      Clock clock,
                      @Value("${app.otp.sms.enabled:false}") boolean smsEnabled,
                      @Value("${app.otp.pepper:}") String configuredPepper,
                      Environment environment) {
        this.repository = repository;
        this.sender = sender;
        this.turnstileVerifier = turnstileVerifier;
        this.rateLimiter = rateLimiter;
        this.clock = clock;
        this.smsEnabled = smsEnabled;
        this.pepper = resolvePepper(configuredPepper, environment.acceptsProfiles(Profiles.of("prod")));
    }

    public boolean isSmsEnabled() {
        return smsEnabled;
    }

    /**
     * Checks limits and the bot check, stores a hashed code and sends it.
     * Deliberately not transactional: the email is sent with no DB connection held.
     */
    public OtpRequestResponse requestCode(OtpChannel channel, String rawDestination, String captchaToken, String clientIp) {
        String destination = normalizeDestination(channel, rawDestination);
        rateLimiter.acquireOtpRequestForIp(clientIp);
        turnstileVerifier.verify(captchaToken, clientIp);
        rateLimiter.acquireOtpRequestForDestination(destination);

        Instant now = clock.instant();
        String code = generateCode();
        OtpChallenge challenge = new OtpChallenge();
        challenge.setId(UUID.randomUUID());
        challenge.setChannel(channel);
        challenge.setDestination(destination);
        challenge.setCodeHash(HexFormat.of().formatHex(hmac(challenge.getId(), code)));
        challenge.setAttempts(0);
        challenge.setMaxAttempts(MAX_ATTEMPTS);
        challenge.setCreatedAt(now);
        challenge.setExpiresAt(now.plus(CODE_TTL));
        challenge.setResendAvailableAt(now.plus(AuthRateLimiter.OTP_RESEND_COOLDOWN));
        challenge.setRequestIp(clientIp);
        repository.save(challenge);

        try {
            sender.send(channel, destination, code, CODE_TTL);
        } catch (RuntimeException ex) {
            repository.deleteById(challenge.getId());
            rateLimiter.releaseOtpRequestForDestination(destination);
            if (ex instanceof OtpDeliveryException deliveryException) {
                throw deliveryException;
            }
            log.error("Login code delivery failed: {}", ex.getClass().getSimpleName());
            throw new OtpDeliveryException(ex);
        }

        // Only the newest code for a destination stays usable.
        repository.supersedeOpenChallenges(destination, challenge.getId(), now);
        log.info("Login code sent: channel={} to={}", channel, mask(channel, destination));

        return new OtpRequestResponse(
                challenge.getId(),
                mask(channel, destination),
                CODE_TTL.toSeconds(),
                AuthRateLimiter.OTP_RESEND_COOLDOWN.toSeconds());
    }

    /**
     * Checks a code and marks the challenge used. Call it outside any transaction so it commits
     * on its own: a matched code then stays spent even if the login is refused afterwards.
     * A wrong code still commits its attempt count, hence noRollbackFor.
     */
    @Transactional(noRollbackFor = OtpVerificationException.class)
    public VerifiedDestination verifyCode(UUID challengeId, String code) {
        Instant now = clock.instant();
        OtpChallenge challenge = repository.findForUpdate(challengeId)
                .orElseThrow(() -> new OtpVerificationException(EXPIRED_MESSAGE, 0));
        if (!challenge.isUsable(now)) {
            throw new OtpVerificationException(EXPIRED_MESSAGE, 0);
        }

        byte[] expected = HexFormat.of().parseHex(challenge.getCodeHash());
        byte[] actual = hmac(challenge.getId(), code == null ? "" : code);
        if (!MessageDigest.isEqual(expected, actual)) {
            challenge.setAttempts(challenge.getAttempts() + 1);
            repository.save(challenge);
            int attemptsLeft = challenge.getMaxAttempts() - challenge.getAttempts();
            if (attemptsLeft <= 0) {
                throw new OtpVerificationException(EXPIRED_MESSAGE, 0);
            }
            throw new OtpVerificationException(
                    "Wrong code, " + attemptsLeft + (attemptsLeft == 1 ? " attempt left" : " attempts left"),
                    attemptsLeft);
        }

        challenge.setConsumedAt(now);
        repository.save(challenge);
        return new VerifiedDestination(challenge.getChannel(), challenge.getDestination());
    }

    /** Old rows are useless after a few minutes; keep a day for troubleshooting. */
    @Scheduled(cron = "0 30 3 * * *", zone = "Asia/Kolkata")
    public void purgeOldChallenges() {
        int deleted = repository.deleteCreatedBefore(clock.instant().minus(Duration.ofDays(1)));
        if (deleted > 0) {
            log.info("Purged {} old login-code challenges", deleted);
        }
    }

    String normalizeDestination(OtpChannel channel, String rawDestination) {
        String value = rawDestination == null ? "" : rawDestination.trim();
        if (channel == OtpChannel.SMS) {
            if (!smsEnabled) {
                throw new BadRequestException(SMS_DISABLED_MESSAGE);
            }
            String digits = value.replaceAll("\\D", "");
            if (digits.length() == 12 && digits.startsWith("91")) {
                digits = digits.substring(2);
            }
            if (!INDIAN_MOBILE.matcher(digits).matches()) {
                throw new BadRequestException(INVALID_MOBILE_MESSAGE);
            }
            return "+91" + digits;
        }

        String email = value.toLowerCase(Locale.ROOT);
        if (email.length() > MAX_EMAIL_LENGTH || !EMAIL.matcher(email).matches()) {
            throw new BadRequestException(INVALID_EMAIL_MESSAGE);
        }
        return email;
    }

    static String mask(OtpChannel channel, String destination) {
        if (channel == OtpChannel.SMS) {
            return "+91 ******" + destination.substring(destination.length() - 4);
        }
        int at = destination.indexOf('@');
        return destination.charAt(0) + "***" + destination.substring(at);
    }

    private String generateCode() {
        return String.format("%06d", random.nextInt(1_000_000));
    }

    private byte[] hmac(UUID challengeId, String code) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(pepper, HMAC_ALGORITHM));
            return mac.doFinal((challengeId.toString() + code).getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("HmacSHA256 is not available", ex);
        }
    }

    /**
     * Production must have a real, stable pepper: startup fails without one. Elsewhere a missing
     * pepper falls back to a random per-process one, so local runs and tests need no setup.
     */
    private static byte[] resolvePepper(String configuredPepper, boolean prod) {
        byte[] configured = StringUtils.hasText(configuredPepper)
                ? configuredPepper.trim().getBytes(StandardCharsets.UTF_8)
                : new byte[0];
        if (prod && configured.length < MIN_PROD_PEPPER_BYTES) {
            throw new IllegalStateException("APP_OTP_PEPPER must be set to at least " + MIN_PROD_PEPPER_BYTES
                    + " bytes when the prod profile is active (e.g. openssl rand -base64 48)");
        }
        if (configured.length > 0) {
            return configured;
        }
        log.warn("APP_OTP_PEPPER is not set: using a random per-process pepper. Login codes will not survive a restart.");
        byte[] generated = new byte[32];
        new SecureRandom().nextBytes(generated);
        return generated;
    }

    public record VerifiedDestination(OtpChannel channel, String destination) {
    }
}
