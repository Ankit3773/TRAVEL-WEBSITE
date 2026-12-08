package com.travel.travelapp.security;

import com.travel.travelapp.entity.AppUser;
import com.travel.travelapp.entity.AuthProvider;
import com.travel.travelapp.entity.UserRole;
import com.travel.travelapp.repository.UserRepository;
import com.travel.travelapp.service.EmailOwnershipService;
import com.travel.travelapp.service.EmailService;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.oauth2.client.userinfo.DefaultOAuth2UserService;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserRequest;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Handles the OAuth2 user after Google redirects back.
 * Finds or creates the local AppUser and wraps it in an OAuth2User.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class CustomOAuth2UserService extends DefaultOAuth2UserService {

    /** OAuth2 error code for an admin account; the failure handler turns it into ?error=admin_account. */
    public static final String ADMIN_ACCOUNT_ERROR = "admin_account";

    private final UserRepository userRepository;
    private final EmailOwnershipService emailOwnership;
    private final EmailService emailService;

    @Override
    @Transactional
    public OAuth2User loadUser(OAuth2UserRequest userRequest) throws OAuth2AuthenticationException {
        OAuth2User oAuth2User = super.loadUser(userRequest);
        Map<String, Object> attrs = oAuth2User.getAttributes();

        String googleId  = (String) attrs.get("sub");
        String email     = normalizeEmail((String) attrs.get("email"));
        String name      = resolveName(attrs);
        String picture   = (String) attrs.get("picture");

        if (email == null || email.isBlank()) {
            throw new OAuth2AuthenticationException("google_no_email");
        }

        AppUser user = resolveUser(googleId, email, name, picture);
        log.info("OAuth2 login: userId={} email={} provider=GOOGLE", user.getId(), email);

        return new OAuth2AppUserPrincipal(user, attrs);
    }

    AppUser resolveUser(String googleId, String email, String name, String picture) {
        // 1. Try to find by googleId first (most accurate)
        return userRepository.findByGoogleId(googleId).map(user -> {
            refuseAdmin(user);
            boolean changed = false;
            if (picture != null && !picture.equals(user.getProfilePicture())) {
                user.setProfilePicture(picture);
                changed = true;
            }
            if (emailOwnership.confirmOwnership(user)) {
                changed = true;
            }
            if (changed) userRepository.save(user);
            return user;

        }).orElseGet(() ->
            // 2. Fall back to email lookup (handles existing LOCAL accounts signing in via Google)
            userRepository.findByEmailIgnoreCase(email).map(existing -> {
                refuseAdmin(existing);
                existing.setGoogleId(googleId);
                existing.setProvider(AuthProvider.GOOGLE);
                emailOwnership.confirmOwnership(existing);
                if (picture != null) existing.setProfilePicture(picture);
                return userRepository.save(existing);

            }).orElseGet(() -> {
                // 3. Brand-new user — auto-register
                AppUser fresh = new AppUser();
                fresh.setName(name);
                fresh.setEmail(email);
                fresh.setPasswordHash(emailOwnership.randomPasswordHash());
                fresh.setRole(UserRole.CUSTOMER);
                fresh.setActive(true);
                fresh.setProvider(AuthProvider.GOOGLE);
                fresh.setGoogleId(googleId);
                fresh.setEmailVerified(true);
                fresh.setProfilePicture(picture);
                AppUser saved = userRepository.save(fresh);
                emailService.sendWelcomeEmail(saved.getEmail(), saved.getName());
                log.info("Auto-registered new Google user: {}", email);
                return saved;
            })
        );
    }

    /**
     * Admins sign in with their password on the admin console only. Refused before anything is
     * changed, so the account never gets a Google link and owning the mailbox grants no admin rights.
     */
    private void refuseAdmin(AppUser user) {
        if (user.getRole() == UserRole.ADMIN) {
            log.warn("Google sign-in refused for admin userId={}", user.getId());
            throw new OAuth2AuthenticationException(
                    new OAuth2Error(ADMIN_ACCOUNT_ERROR), "Admin accounts sign in on the admin console");
        }
    }

    private String normalizeEmail(String raw) {
        return raw == null ? null : raw.trim().toLowerCase();
    }

    private String resolveName(Map<String, Object> attrs) {
        String name = (String) attrs.get("name");
        if (name != null && !name.isBlank()) return name.trim();
        String email = (String) attrs.get("email");
        if (email != null && email.contains("@")) return email.substring(0, email.indexOf('@'));
        return "Google User";
    }
}
