package com.travel.travelapp.security;

import com.travel.travelapp.entity.AppUser;
import com.travel.travelapp.entity.AuthProvider;
import com.travel.travelapp.entity.UserRole;
import com.travel.travelapp.repository.UserRepository;
import com.travel.travelapp.service.EmailService;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.client.userinfo.DefaultOAuth2UserService;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserRequest;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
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

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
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

    private AppUser resolveUser(String googleId, String email, String name, String picture) {
        // 1. Try to find by googleId first (most accurate)
        return userRepository.findByGoogleId(googleId).map(user -> {
            boolean changed = false;
            if (picture != null && !picture.equals(user.getProfilePicture())) {
                user.setProfilePicture(picture);
                changed = true;
            }
            if (!Boolean.TRUE.equals(user.getEmailVerified())) {
                user.setEmailVerified(true);
                changed = true;
            }
            if (changed) userRepository.save(user);
            return user;

        }).orElseGet(() ->
            // 2. Fall back to email lookup (handles existing LOCAL accounts signing in via Google)
            userRepository.findByEmailIgnoreCase(email).map(existing -> {
                existing.setGoogleId(googleId);
                existing.setProvider(AuthProvider.GOOGLE);
                existing.setEmailVerified(true);
                if (picture != null) existing.setProfilePicture(picture);
                return userRepository.save(existing);

            }).orElseGet(() -> {
                // 3. Brand-new user — auto-register
                AppUser fresh = new AppUser();
                fresh.setName(name);
                fresh.setEmail(email);
                fresh.setPasswordHash(passwordEncoder.encode(UUID.randomUUID().toString()));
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
