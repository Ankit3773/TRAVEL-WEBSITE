package com.travel.travelapp.service;

import com.travel.travelapp.exception.TooManyRequestsException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * In-memory sliding-window limits for the auth endpoints (we run one instance).
 * Each key keeps the timestamps of its recent events; a call is allowed while the
 * number of timestamps inside every window is below that window's limit.
 * {@code ConcurrentHashMap.compute} makes check-and-record atomic per key.
 */
@Component
public class AuthRateLimiter {

    public static final Duration OTP_RESEND_COOLDOWN = Duration.ofSeconds(30);

    static final Limit OTP_REQUESTS_PER_IP =
            new Limit(20, Duration.ofHours(1), "Too many code requests from this network. Try again later.");
    static final Limit OTP_COOLDOWN_PER_DESTINATION =
            new Limit(1, OTP_RESEND_COOLDOWN, "Please wait before requesting another code");
    static final Limit OTP_REQUESTS_PER_DESTINATION =
            new Limit(5, Duration.ofHours(1), "Too many codes requested. Try again later.");
    static final Limit OTP_VERIFIES_PER_IP =
            new Limit(10, Duration.ofMinutes(1), "Too many attempts. Wait a minute and try again.");
    static final Limit LOGIN_FAILURES =
            new Limit(5, Duration.ofMinutes(15), "Too many failed logins. Try again later.");

    /** Longest window above; older timestamps are irrelevant to every limit. */
    private static final Duration MAX_WINDOW = Duration.ofHours(1);

    private final Clock clock;
    private final ConcurrentMap<String, Deque<Instant>> events = new ConcurrentHashMap<>();

    public AuthRateLimiter(Clock clock) {
        this.clock = clock;
    }

    public void acquireOtpRequestForIp(String ip) {
        acquire("otp-ip:" + ip, OTP_REQUESTS_PER_IP);
    }

    public void acquireOtpRequestForDestination(String destination) {
        acquire(destinationKey(destination), OTP_COOLDOWN_PER_DESTINATION, OTP_REQUESTS_PER_DESTINATION);
    }

    /** Gives back the destination quota when the code could not be sent, so the user can retry at once. */
    public void releaseOtpRequestForDestination(String destination) {
        events.computeIfPresent(destinationKey(destination), (key, deque) -> {
            deque.pollLast();
            return deque.isEmpty() ? null : deque;
        });
    }

    public void acquireOtpVerifyForIp(String ip) {
        acquire("otp-verify-ip:" + ip, OTP_VERIFIES_PER_IP);
    }

    public void checkLoginAllowed(String email, String ip) {
        Instant now = clock.instant();
        long[] wait = {0};
        events.computeIfPresent(loginKey(email, ip), (key, deque) -> {
            prune(deque, now);
            wait[0] = secondsUntilAllowed(deque, now, LOGIN_FAILURES);
            return deque.isEmpty() ? null : deque;
        });
        if (wait[0] > 0) {
            throw new TooManyRequestsException(LOGIN_FAILURES.message(), wait[0]);
        }
    }

    public void recordLoginFailure(String email, String ip) {
        Instant now = clock.instant();
        events.compute(loginKey(email, ip), (key, existing) -> {
            Deque<Instant> deque = existing != null ? existing : new ArrayDeque<>();
            prune(deque, now);
            deque.addLast(now);
            return deque;
        });
    }

    public void clearLoginFailures(String email, String ip) {
        events.remove(loginKey(email, ip));
    }

    /** Drops expired timestamps so the map does not grow without bound. */
    @Scheduled(fixedDelay = 600_000, initialDelay = 600_000)
    public void sweep() {
        Instant now = clock.instant();
        for (String key : events.keySet()) {
            events.computeIfPresent(key, (k, deque) -> {
                prune(deque, now);
                return deque.isEmpty() ? null : deque;
            });
        }
    }

    private void acquire(String key, Limit... limits) {
        Instant now = clock.instant();
        long[] wait = {0};
        Limit[] blockedBy = {null};
        events.compute(key, (k, existing) -> {
            Deque<Instant> deque = existing != null ? existing : new ArrayDeque<>();
            prune(deque, now);
            for (Limit limit : limits) {
                long seconds = secondsUntilAllowed(deque, now, limit);
                if (seconds > wait[0]) {
                    wait[0] = seconds;
                    blockedBy[0] = limit;
                }
            }
            if (blockedBy[0] == null) {
                deque.addLast(now);
            }
            return deque.isEmpty() ? null : deque;
        });
        if (blockedBy[0] != null) {
            throw new TooManyRequestsException(blockedBy[0].message(), wait[0]);
        }
    }

    /** 0 if another event fits in the window, otherwise the seconds until the oldest blocking one expires. */
    private static long secondsUntilAllowed(Deque<Instant> deque, Instant now, Limit limit) {
        Instant windowStart = now.minus(limit.window());
        int inWindow = 0;
        Instant oldestInWindow = null;
        // Timestamps are appended in order, so walk from the newest end.
        Iterator<Instant> newestFirst = deque.descendingIterator();
        while (newestFirst.hasNext()) {
            Instant at = newestFirst.next();
            if (!at.isAfter(windowStart)) {
                break;
            }
            inWindow++;
            if (inWindow == limit.max()) {
                oldestInWindow = at;
            }
        }
        if (inWindow < limit.max()) {
            return 0;
        }
        Duration remaining = Duration.between(now, oldestInWindow.plus(limit.window()));
        return Math.max(1, (remaining.toMillis() + 999) / 1000);
    }

    private static void prune(Deque<Instant> deque, Instant now) {
        Instant cutoff = now.minus(MAX_WINDOW);
        while (!deque.isEmpty() && !deque.peekFirst().isAfter(cutoff)) {
            deque.pollFirst();
        }
    }

    private static String destinationKey(String destination) {
        return "otp-dest:" + destination;
    }

    private static String loginKey(String email, String ip) {
        return "login:" + (email == null ? "" : email.trim().toLowerCase(Locale.ROOT)) + "|" + ip;
    }

    record Limit(int max, Duration window, String message) {
    }
}
