package com.travel.travelapp.support;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

/** BCrypt that counts how often each raw password reached a password check. Thread-safe. */
public class CountingPasswordEncoder implements PasswordEncoder {

    private final PasswordEncoder delegate = new BCryptPasswordEncoder();
    private final ConcurrentMap<String, AtomicInteger> checks = new ConcurrentHashMap<>();

    @Override
    public String encode(CharSequence rawPassword) {
        return delegate.encode(rawPassword);
    }

    @Override
    public boolean matches(CharSequence rawPassword, String encodedPassword) {
        checks.computeIfAbsent(rawPassword.toString(), key -> new AtomicInteger()).incrementAndGet();
        return delegate.matches(rawPassword, encodedPassword);
    }

    public int checksOf(String rawPassword) {
        AtomicInteger count = checks.get(rawPassword);
        return count == null ? 0 : count.get();
    }
}
