package com.travel.travelapp.service;

import com.travel.travelapp.dto.AdminSetupStatusResponse;
import com.travel.travelapp.dto.AuthResponse;
import com.travel.travelapp.dto.FirstAdminSetupRequest;
import com.travel.travelapp.dto.ForgotPasswordRequest;
import com.travel.travelapp.dto.ForgotPasswordResponse;
import com.travel.travelapp.dto.LoginRequest;
import com.travel.travelapp.dto.MessageResponse;
import com.travel.travelapp.dto.RegisterRequest;
import com.travel.travelapp.dto.ResetPasswordRequest;
import com.travel.travelapp.entity.AppUser;
import com.travel.travelapp.entity.AuthProvider;
import com.travel.travelapp.entity.OtpChannel;
import com.travel.travelapp.entity.UserRole;
import com.travel.travelapp.exception.BadRequestException;
import com.travel.travelapp.exception.OtpVerificationException;
import com.travel.travelapp.exception.ResourceNotFoundException;
import com.travel.travelapp.repository.UserRepository;
import com.travel.travelapp.security.JwtService;
import java.time.LocalDateTime;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Slf4j
public class AuthService {

    private static final int RESET_TOKEN_EXPIRY_MINUTES = 30;

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final GoogleIdentityService googleIdentityService;
    private final EmailService emailService;
    private final OtpService otpService;
    private final AuthRateLimiter rateLimiter;

    @Transactional
    public AuthResponse registerCustomer(RegisterRequest request) {
        if (userRepository.existsByEmailIgnoreCase(request.getEmail())) {
            throw new BadRequestException("Email already registered");
        }

        AppUser user = new AppUser();
        user.setName(request.getName().trim());
        user.setEmail(request.getEmail().trim().toLowerCase());
        user.setPasswordHash(passwordEncoder.encode(request.getPassword()));
        user.setRole(UserRole.CUSTOMER);
        user.setActive(true);

        AppUser saved = userRepository.save(user);
        emailService.sendWelcomeEmail(saved.getEmail(), saved.getName());
        return buildAuthResponse(saved);
    }

    /** Password login (the admin console). 5 failures per 15 min per email+IP lock it with 429. */
    public AuthResponse login(LoginRequest request, String clientIp) {
        String normalizedEmail = request.getEmail().trim().toLowerCase();
        rateLimiter.checkLoginAllowed(normalizedEmail, clientIp);

        try {
            AppUser user = userRepository.findByEmailIgnoreCase(normalizedEmail)
                    .orElseThrow(() -> new BadCredentialsException("Invalid email or password"));

            if (!Boolean.TRUE.equals(user.getActive())
                    || !passwordEncoder.matches(request.getPassword(), user.getPasswordHash())) {
                throw new BadCredentialsException("Invalid email or password");
            }

            rateLimiter.clearLoginFailures(normalizedEmail, clientIp);
            return buildAuthResponse(user);
        } catch (BadCredentialsException ex) {
            rateLimiter.recordLoginFailure(normalizedEmail, clientIp);
            throw ex;
        }
    }

    /**
     * Email-code login: consumes the challenge and finds or creates the customer in one
     * transaction. A wrong code must still commit its attempt count, hence noRollbackFor.
     */
    @Transactional(noRollbackFor = OtpVerificationException.class)
    public AuthResponse loginWithOtp(UUID challengeId, String code) {
        OtpService.VerifiedDestination verified = otpService.verifyCode(challengeId, code);
        if (verified.channel() != OtpChannel.EMAIL) {
            throw new BadRequestException("Mobile login is coming soon");
        }

        boolean[] isNewUser = {false};
        AppUser user = userRepository.findByEmailIgnoreCase(verified.destination())
                .orElseGet(() -> {
                    isNewUser[0] = true;
                    return createEmailCustomer(verified.destination());
                });

        if (user.getRole() == UserRole.ADMIN) {
            throw new BadRequestException("Admin accounts sign in on the admin console");
        }
        if (!Boolean.TRUE.equals(user.getActive())) {
            throw new BadRequestException("This account is disabled. Please contact support.");
        }
        if (!Boolean.TRUE.equals(user.getEmailVerified())) {
            user.setEmailVerified(true);
            user = userRepository.save(user);
        }
        if (isNewUser[0]) {
            emailService.sendWelcomeEmail(user.getEmail(), user.getName());
        }

        return buildAuthResponse(user, isNewUser[0]);
    }

    /** "What should we call you?" — returns a fresh token because the JWT carries the name. */
    @Transactional
    public AuthResponse updateProfileName(String email, String rawName) {
        String name = rawName == null ? "" : rawName.replaceAll("\\p{Cntrl}", "").trim().replaceAll("\\s+", " ");
        if (name.isEmpty() || name.length() > 80) {
            throw new BadRequestException("Please enter your name (up to 80 characters)");
        }

        AppUser user = getUserByEmail(email);
        user.setName(name);
        return buildAuthResponse(userRepository.save(user));
    }

    public AdminSetupStatusResponse getAdminSetupStatus() {
        boolean adminExists = userRepository.existsByRole(UserRole.ADMIN);
        return new AdminSetupStatusResponse(adminExists, !adminExists);
    }

    @Transactional
    public AuthResponse createFirstAdmin(FirstAdminSetupRequest request) {
        if (userRepository.existsByRole(UserRole.ADMIN)) {
            throw new BadRequestException("Admin account already exists");
        }

        String normalizedEmail = request.getEmail().trim().toLowerCase();
        if (userRepository.existsByEmailIgnoreCase(normalizedEmail)) {
            throw new BadRequestException("Email already registered");
        }

        AppUser admin = new AppUser();
        admin.setName(request.getName().trim());
        admin.setEmail(normalizedEmail);
        admin.setPasswordHash(passwordEncoder.encode(request.getPassword()));
        admin.setRole(UserRole.ADMIN);
        admin.setActive(true);

        AppUser saved = userRepository.save(admin);
        return buildAuthResponse(saved);
    }

    @Transactional
    public AuthResponse authenticateWithGoogle(String credential) {
        GoogleIdentityService.GoogleProfile profile = googleIdentityService.verifyCredential(credential);

        boolean[] isNewUser = {false};
        AppUser user = userRepository.findByEmailIgnoreCase(profile.email())
                .orElseGet(() -> {
                    isNewUser[0] = true;
                    AppUser newUser = new AppUser();
                    newUser.setName(resolveGoogleDisplayName(profile));
                    newUser.setEmail(profile.email());
                    newUser.setPasswordHash(passwordEncoder.encode(UUID.randomUUID().toString()));
                    newUser.setRole(UserRole.CUSTOMER);
                    newUser.setActive(true);
                    newUser.setProvider(AuthProvider.GOOGLE);
                    newUser.setGoogleId(profile.subject());
                    newUser.setEmailVerified(true);
                    return userRepository.save(newUser);
                });

        // Backfill provider/googleId for existing users who first used the GIS flow.
        // Google only issues credentials for verified emails (checked in GoogleIdentityService).
        if (user.getGoogleId() == null || !Boolean.TRUE.equals(user.getEmailVerified())) {
            if (user.getGoogleId() == null) {
                user.setGoogleId(profile.subject());
                user.setProvider(AuthProvider.GOOGLE);
            }
            user.setEmailVerified(true);
            user = userRepository.save(user);
        }

        if (!Boolean.TRUE.equals(user.getActive())) {
            throw new BadCredentialsException("Account is inactive");
        }

        if (isNewUser[0]) {
            emailService.sendWelcomeEmail(user.getEmail(), user.getName());
        }

        return buildAuthResponse(user);
    }

    @Transactional
    public ForgotPasswordResponse forgotPassword(ForgotPasswordRequest request) {
        String normalizedEmail = request.getEmail().trim().toLowerCase();
        String token = null;

        AppUser user = userRepository.findByEmailIgnoreCase(normalizedEmail).orElse(null);
        if (user != null) {
            token = UUID.randomUUID().toString();
            user.setPasswordResetToken(token);
            user.setPasswordResetTokenExpiresAt(LocalDateTime.now().plusMinutes(RESET_TOKEN_EXPIRY_MINUTES));
            userRepository.save(user);
            log.info("Password reset token generated for {} (token prefix: {}...)", normalizedEmail, token.substring(0, 8));
        }

        return ForgotPasswordResponse.builder()
                .message("If that email is registered, password reset instructions have been generated.")
                .build();
    }

    @Transactional
    public MessageResponse resetPassword(ResetPasswordRequest request) {
        AppUser user = userRepository.findByPasswordResetToken(request.getToken().trim())
                .orElseThrow(() -> new BadRequestException("Invalid or expired reset token"));

        if (user.getPasswordResetTokenExpiresAt() == null
                || user.getPasswordResetTokenExpiresAt().isBefore(LocalDateTime.now())) {
            throw new BadRequestException("Invalid or expired reset token");
        }

        user.setPasswordHash(passwordEncoder.encode(request.getNewPassword()));
        user.setPasswordResetToken(null);
        user.setPasswordResetTokenExpiresAt(null);
        userRepository.save(user);

        return MessageResponse.builder().message("Password reset successful").build();
    }

    public AppUser getUserByEmail(String email) {
        return userRepository.findByEmailIgnoreCase(email)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
    }

    private AuthResponse buildAuthResponse(AppUser user) {
        return buildAuthResponse(user, null);
    }

    private AuthResponse buildAuthResponse(AppUser user, Boolean newUser) {
        return AuthResponse.builder()
                .token(jwtService.generateToken(user))
                .tokenType("Bearer")
                .userId(user.getId())
                .name(user.getName())
                .email(user.getEmail())
                .role(user.getRole())
                .newUser(newUser)
                .build();
    }

    private AppUser createEmailCustomer(String email) {
        AppUser user = new AppUser();
        user.setName(nameFromEmail(email, "Traveller"));
        user.setEmail(email);
        // No customer passwords: store a random one so the NOT NULL column stays valid.
        user.setPasswordHash(passwordEncoder.encode(UUID.randomUUID().toString()));
        user.setRole(UserRole.CUSTOMER);
        user.setActive(true);
        user.setEmailVerified(true);
        return userRepository.save(user);
    }

    private String resolveGoogleDisplayName(GoogleIdentityService.GoogleProfile profile) {
        if (profile.name() != null && !profile.name().isBlank()) {
            return profile.name().trim();
        }
        return nameFromEmail(profile.email(), "Google User");
    }

    /** The email's local part, e.g. "ankit" for ankit@example.com. */
    private static String nameFromEmail(String email, String fallback) {
        int atIndex = email.indexOf('@');
        if (atIndex > 0) {
            String localPart = email.substring(0, atIndex);
            return localPart.length() > 80 ? localPart.substring(0, 80) : localPart;
        }
        return fallback;
    }
}
