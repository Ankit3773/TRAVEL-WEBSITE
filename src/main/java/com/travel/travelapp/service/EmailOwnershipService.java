package com.travel.travelapp.service;

import com.travel.travelapp.entity.AppUser;
import com.travel.travelapp.entity.UserRole;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * Records the first proof that someone owns an account's mailbox (an email code or Google).
 *
 * <p>Before that proof, anyone could have signed up with the address and a password of their
 * choosing (account pre-hijacking). So when a customer account is verified for the first time,
 * its old password is replaced with a random one nobody knows. Admin passwords come from the
 * admin setup rather than public sign-up, so they are kept.
 */
@Service
@RequiredArgsConstructor
public class EmailOwnershipService {

    private final PasswordEncoder passwordEncoder;

    /** Returns true if the user changed and must be saved. */
    public boolean confirmOwnership(AppUser user) {
        if (Boolean.TRUE.equals(user.getEmailVerified())) {
            return false;
        }
        if (user.getRole() != UserRole.ADMIN) {
            user.setPasswordHash(randomPasswordHash());
        }
        user.setEmailVerified(true);
        return true;
    }

    /** Customers have no password; this keeps the NOT NULL column filled with one nobody knows. */
    public String randomPasswordHash() {
        return passwordEncoder.encode(UUID.randomUUID().toString());
    }
}
