package com.travel.travelapp.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.travel.travelapp.dto.OtpRequestResponse;
import com.travel.travelapp.entity.OtpChallenge;
import com.travel.travelapp.entity.OtpChannel;
import com.travel.travelapp.exception.BadRequestException;
import com.travel.travelapp.exception.OtpDeliveryException;
import com.travel.travelapp.exception.OtpVerificationException;
import com.travel.travelapp.exception.TooManyRequestsException;
import com.travel.travelapp.repository.OtpChallengeRepository;
import com.travel.travelapp.repository.UserRepository;
import com.travel.travelapp.support.CapturingOtpSender;
import com.travel.travelapp.support.MutableClock;
import java.lang.reflect.Constructor;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class OtpServiceTest {

    private static final String PEPPER = "unit-test-pepper";
    private static final String IP = "203.0.113.10";

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-09T10:00:00Z"));
    private final Map<UUID, OtpChallenge> store = new HashMap<>();
    private final CapturingOtpSender sender = new CapturingOtpSender();
    private TurnstileVerifier turnstileVerifier;
    private OtpService otpService;

    @BeforeEach
    void setUp() {
        turnstileVerifier = mock(TurnstileVerifier.class);
        otpService = newService(PEPPER, new MockEnvironment());
    }

    @Test
    void codeIsStoredOnlyAsHmacNeverInPlainText() throws Exception {
        OtpRequestResponse response = request("asha@example.com");
        String code = sender.lastCodeFor("asha@example.com");
        OtpChallenge stored = store.get(response.challengeId());

        assertThat(code).matches("\\d{6}");
        assertThat(stored.getCodeHash())
                .hasSize(64)
                .doesNotContain(code)
                .isEqualTo(hmacHex(PEPPER, response.challengeId() + code));
    }

    @Test
    void codeWorksUntilExpiryAndNotAfter() {
        OtpRequestResponse early = request("early@example.com");
        clock.advance(Duration.ofMinutes(4).plusSeconds(59));
        assertThat(otpService.verifyCode(early.challengeId(), sender.lastCodeFor("early@example.com")).destination())
                .isEqualTo("early@example.com");

        OtpRequestResponse late = request("late@example.com");
        clock.advance(Duration.ofMinutes(5));
        assertThatThrownBy(() -> otpService.verifyCode(late.challengeId(), sender.lastCodeFor("late@example.com")))
                .isInstanceOf(OtpVerificationException.class)
                .hasMessage(OtpService.EXPIRED_MESSAGE);
    }

    @Test
    void challengeLocksAfterFiveWrongAttempts() {
        OtpRequestResponse response = request("lock@example.com");
        String rightCode = sender.lastCodeFor("lock@example.com");
        String wrongCode = rightCode.equals("000000") ? "111111" : "000000";

        for (int attemptsLeft = 4; attemptsLeft >= 1; attemptsLeft--) {
            int expectedLeft = attemptsLeft;
            assertThatThrownBy(() -> otpService.verifyCode(response.challengeId(), wrongCode))
                    .isInstanceOfSatisfying(OtpVerificationException.class, ex -> {
                        assertThat(ex.getAttemptsLeft()).isEqualTo(expectedLeft);
                        assertThat(ex.getMessage()).startsWith("Wrong code, " + expectedLeft + " attempt");
                    });
        }
        assertThatThrownBy(() -> otpService.verifyCode(response.challengeId(), wrongCode))
                .isInstanceOfSatisfying(OtpVerificationException.class, ex -> {
                    assertThat(ex.getAttemptsLeft()).isZero();
                    assertThat(ex.getMessage()).isEqualTo(OtpService.EXPIRED_MESSAGE);
                });

        // Even the right code no longer works.
        assertThatThrownBy(() -> otpService.verifyCode(response.challengeId(), rightCode))
                .isInstanceOf(OtpVerificationException.class)
                .hasMessage(OtpService.EXPIRED_MESSAGE);
        assertThat(store.get(response.challengeId()).getAttempts()).isEqualTo(5);
    }

    @Test
    void resendIsBlockedForThirtySecondsAndTheNewCodeReplacesTheOld() {
        OtpRequestResponse first = request("cool@example.com");
        String firstCode = sender.lastCodeFor("cool@example.com");
        assertThat(first.resendAfterSeconds()).isEqualTo(30);

        clock.advance(Duration.ofSeconds(10));
        assertThatThrownBy(() -> request("cool@example.com"))
                .isInstanceOfSatisfying(TooManyRequestsException.class,
                        ex -> assertThat(ex.getRetryAfterSeconds()).isEqualTo(20));

        clock.advance(Duration.ofSeconds(20));
        OtpRequestResponse second = request("cool@example.com");
        assertThat(sender.sentCount("cool@example.com")).isEqualTo(2);

        assertThatThrownBy(() -> otpService.verifyCode(first.challengeId(), firstCode))
                .isInstanceOf(OtpVerificationException.class)
                .hasMessage(OtpService.EXPIRED_MESSAGE);
        assertThat(otpService.verifyCode(second.challengeId(), sender.lastCodeFor("cool@example.com")).destination())
                .isEqualTo("cool@example.com");
    }

    @Test
    void responseIsTheSameForKnownAndUnknownEmails() {
        // Structural guarantee: issuing a code cannot look up accounts at all.
        for (Constructor<?> constructor : OtpService.class.getConstructors()) {
            assertThat(Arrays.asList(constructor.getParameterTypes())).doesNotContain(UserRepository.class);
        }

        OtpRequestResponse a = request("someone@example.com");
        OtpRequestResponse b = request("nobody-has-this@example.com");

        assertThat(a.expiresInSeconds()).isEqualTo(b.expiresInSeconds()).isEqualTo(300);
        assertThat(a.resendAfterSeconds()).isEqualTo(b.resendAfterSeconds()).isEqualTo(30);
        assertThat(a.maskedDestination()).isEqualTo("s***@example.com");
        assertThat(b.maskedDestination()).isEqualTo("n***@example.com");
        assertThat(sender.sentCount("someone@example.com")).isEqualTo(1);
        assertThat(sender.sentCount("nobody-has-this@example.com")).isEqualTo(1);
    }

    @Test
    void consumedChallengeCannotBeReused() {
        OtpRequestResponse response = request("once@example.com");
        String code = sender.lastCodeFor("once@example.com");

        assertThat(otpService.verifyCode(response.challengeId(), code).destination()).isEqualTo("once@example.com");
        assertThat(store.get(response.challengeId()).getConsumedAt()).isNotNull();

        assertThatThrownBy(() -> otpService.verifyCode(response.challengeId(), code))
                .isInstanceOf(OtpVerificationException.class)
                .hasMessage(OtpService.EXPIRED_MESSAGE);
    }

    @Test
    void unknownChallengeIdLooksExpired() {
        assertThatThrownBy(() -> otpService.verifyCode(UUID.randomUUID(), "123456"))
                .isInstanceOf(OtpVerificationException.class)
                .hasMessage(OtpService.EXPIRED_MESSAGE);
    }

    @Test
    void emailIsNormalisedAndValidated() {
        OtpRequestResponse response = request("  Mixed.Case@Example.COM ");
        assertThat(store.get(response.challengeId()).getDestination()).isEqualTo("mixed.case@example.com");

        assertThatThrownBy(() -> request("not-an-email"))
                .isInstanceOf(BadRequestException.class)
                .hasMessage(OtpService.INVALID_EMAIL_MESSAGE);
        assertThatThrownBy(() -> request("no-tld@localhost"))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void smsIsRejectedWhileDisabled() {
        assertThatThrownBy(() -> otpService.requestCode(OtpChannel.SMS, "9876543210", null, IP))
                .isInstanceOf(BadRequestException.class)
                .hasMessage(OtpService.SMS_DISABLED_MESSAGE);
        assertThat(store).isEmpty();
    }

    @Test
    void failedBotCheckSendsNothing() {
        doThrow(new BadRequestException(TurnstileVerifier.FAILURE_MESSAGE))
                .when(turnstileVerifier).verify(any(), any());

        assertThatThrownBy(() -> request("bot@example.com"))
                .isInstanceOf(BadRequestException.class)
                .hasMessage(TurnstileVerifier.FAILURE_MESSAGE);
        assertThat(store).isEmpty();
        assertThat(sender.sentCount("bot@example.com")).isZero();
    }

    @Test
    void failedDeliveryLeavesNoChallengeAndAllowsImmediateRetry() {
        sender.failNextSend();
        assertThatThrownBy(() -> request("smtp@example.com"))
                .isInstanceOf(OtpDeliveryException.class)
                .hasMessage(OtpDeliveryException.MESSAGE);
        assertThat(store).isEmpty();

        OtpRequestResponse retry = request("smtp@example.com");
        assertThat(store).containsKey(retry.challengeId());
    }

    @Test
    void prodRefusesToStartWithoutAStrongPepper() {
        MockEnvironment prod = new MockEnvironment();
        prod.setActiveProfiles("prod");
        String thirtyOneBytes = "x".repeat(OtpService.MIN_PROD_PEPPER_BYTES - 1);

        for (String weak : new String[] {null, "", "   ", thirtyOneBytes}) {
            assertThatThrownBy(() -> newService(weak, prod))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("APP_OTP_PEPPER")
                    .hasMessageNotContaining(thirtyOneBytes);
        }
        newService("y".repeat(OtpService.MIN_PROD_PEPPER_BYTES), prod);
    }

    @Test
    void outsideProdAMissingPepperFallsBackToARandomOne() {
        OtpService local = newService("", new MockEnvironment());
        OtpRequestResponse response = local.requestCode(OtpChannel.EMAIL, "dev@example.com", null, IP);

        assertThat(local.verifyCode(response.challengeId(), sender.lastCodeFor("dev@example.com")).destination())
                .isEqualTo("dev@example.com");
    }

    private OtpService newService(String pepper, MockEnvironment environment) {
        return new OtpService(inMemoryRepository(), sender, turnstileVerifier, new AuthRateLimiter(clock), clock,
                false, pepper, environment);
    }

    private OtpRequestResponse request(String email) {
        return otpService.requestCode(OtpChannel.EMAIL, email, null, IP);
    }

    private static String hmacHex(String key, String data) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
    }

    /** A map-backed stand-in for the JPA repository. */
    private OtpChallengeRepository inMemoryRepository() {
        OtpChallengeRepository repository = mock(OtpChallengeRepository.class);
        when(repository.save(any(OtpChallenge.class))).thenAnswer(invocation -> {
            OtpChallenge challenge = invocation.getArgument(0);
            store.put(challenge.getId(), challenge);
            return challenge;
        });
        when(repository.findForUpdate(any(UUID.class)))
                .thenAnswer(invocation -> Optional.ofNullable(store.get(invocation.<UUID>getArgument(0))));
        doAnswer(invocation -> store.remove(invocation.<UUID>getArgument(0)))
                .when(repository).deleteById(any(UUID.class));
        when(repository.supersedeOpenChallenges(any(), any(), any())).thenAnswer(invocation -> {
            String destination = invocation.getArgument(0);
            UUID keepId = invocation.getArgument(1);
            Instant now = invocation.getArgument(2);
            int updated = 0;
            for (OtpChallenge challenge : store.values()) {
                if (challenge.getDestination().equals(destination)
                        && !challenge.getId().equals(keepId)
                        && challenge.getConsumedAt() == null) {
                    challenge.setConsumedAt(now);
                    updated++;
                }
            }
            return updated;
        });
        return repository;
    }
}
