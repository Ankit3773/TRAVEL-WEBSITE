package com.travel.travelapp.service;

import com.travel.travelapp.dto.AdminSetupStatusResponse;
import com.travel.travelapp.dto.AuthResponse;
import com.travel.travelapp.dto.FirstAdminSetupRequest;
import com.travel.travelapp.dto.ForgotPasswordRequest;
import com.travel.travelapp.dto.ForgotPasswordResponse;
import com.travel.travelapp.dto.LoginRequest;
import com.travel.travelapp.dto.MessageResponse;
import com.travel.travelapp.dto.ResetPasswordRequest;
import com.travel.travelapp.entity.AppUser;
import com.travel.travelapp.entity.AuthProvider;
import com.travel.travelapp.entity.OtpChannel;
import com.travel.travelapp.entity.UserRole;
import com.travel.travelapp.exception.BadRequestException;
import com.travel.travelapp.exception.ResourceNotFoundException;
import com.travel.travelapp.repository.UserRepository;
import com.travel.travelapp.security.JwtService;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@RequiredArgsConstructor
@Slf4j
public class AuthService {

    private static final int RESET_TOKEN_EXPIRY_MINUTES = 30;
    private static final String INVALID_CREDENTIALS = "Invalid email or password";
    /** Admins only sign in with a password on the admin console (code and Google sign-in refuse them). */
    public static final String ADMIN_USE_CONSOLE = "Admin accounts sign in on the admin console";

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final GoogleIdentityService googleIdentityService;
    private final EmailService emailService;
    private final OtpService otpService;
    private final AuthRateLimiter rateLimiter;
    private final EmailOwnershipService emailOwnership;
    private final TransactionTemplate transactionTemplate;

    /** Compared against when there is no admin account to check, so timing doesn't reveal admin emails. */
    private volatile String timingDummyHash;

    /**
     * Password login is for the admin console only; customers sign in with an email code or Google.
     * One of the 5 attempts per 15 min (email+IP) is reserved before the password is checked, and a
     * correct password frees them. Every failure gets the same message and costs one bcrypt check.
     */
    public AuthResponse login(LoginRequest request, String clientIp) {
        String normalizedEmail = request.getEmail().trim().toLowerCase();
        rateLimiter.acquireLoginAttempt(normalizedEmail, clientIp);

        AppUser user = userRepository.findByEmailIgnoreCase(normalizedEmail).orElse(null);
        boolean activeAdmin = user != null
                && user.getRole() == UserRole.ADMIN
                && Boolean.TRUE.equals(user.getActive());
        String hashToCheck = activeAdmin ? user.getPasswordHash() : timingDummyHash();
        boolean passwordMatches = passwordEncoder.matches(request.getPassword(), hashToCheck);
        if (!activeAdmin || !passwordMatches) {
            throw new BadCredentialsException(INVALID_CREDENTIALS);
        }

        rateLimiter.clearLoginAttempts(normalizedEmail, clientIp);
        return buildAuthResponse(user);
    }

    /**
     * Email-code login, in two short transactions that never hold a DB connection at the same time.
     * First the code is checked and spent ({@link OtpService#verifyCode} commits on its own, and a
     * wrong code still commits its attempt count). Then the account is found or created. Refusing
     * the account (admin, disabled) therefore cannot roll back the spent code.
     */
    public AuthResponse loginWithOtp(UUID challengeId, String code) {
        OtpService.VerifiedDestination verified = otpService.verifyCode(challengeId, code);
        if (verified.channel() != OtpChannel.EMAIL) {
            throw new BadRequestException("Mobile login is coming soon");
        }

        OtpLogin login = transactionTemplate.execute(status -> findOrCreateCustomer(verified.destination()));
        if (login.newUser()) {
            emailService.sendWelcomeEmail(login.user().getEmail(), login.user().getName());
        }
        return buildAuthResponse(login.user(), login.newUser());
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

        Optional<AppUser> existing = userRepository.findByEmailIgnoreCase(profile.email());
        if (existing.isEmpty()) {
            AppUser newUser = new AppUser();
            newUser.setName(resolveGoogleDisplayName(profile));
            newUser.setEmail(profile.email());
            newUser.setPasswordHash(emailOwnership.randomPasswordHash());
            newUser.setRole(UserRole.CUSTOMER);
            newUser.setActive(true);
            newUser.setProvider(AuthProvider.GOOGLE);
            newUser.setGoogleId(profile.subject());
            newUser.setEmailVerified(true);
            AppUser saved = userRepository.save(newUser);
            emailService.sendWelcomeEmail(saved.getEmail(), saved.getName());
            return buildAuthResponse(saved, true);
        }

        AppUser user = existing.get();
        if (user.getRole() == UserRole.ADMIN) {
            throw new BadRequestException(ADMIN_USE_CONSOLE);
        }
        if (!Boolean.TRUE.equals(user.getActive())) {
            throw new BadCredentialsException("Account is inactive");
        }
        // Google only issues credentials for verified emails (checked in GoogleIdentityService).
        boolean changed = emailOwnership.confirmOwnership(user);
        if (user.getGoogleId() == null) {
            user.setGoogleId(profile.subject());
            user.setProvider(AuthProvider.GOOGLE);
            changed = true;
        }
        if (changed) {
            user = userRepository.save(user);
        }
        return buildAuthResponse(user, false);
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

    /** Runs inside the second loginWithOtp transaction. */
    private OtpLogin findOrCreateCustomer(String email) {
        Optional<AppUser> existing = userRepository.findByEmailIgnoreCase(email);
        if (existing.isEmpty()) {
            return new OtpLogin(createEmailCustomer(email), true);
        }

        AppUser user = existing.get();
        if (user.getRole() == UserRole.ADMIN) {
            throw new BadRequestException(ADMIN_USE_CONSOLE);
        }
        if (!Boolean.TRUE.equals(user.getActive())) {
            throw new BadRequestException("This account is disabled. Please contact support.");
        }
        if (emailOwnership.confirmOwnership(user)) {
            user = userRepository.save(user);
        }
        return new OtpLogin(user, false);
    }

    private AppUser createEmailCustomer(String email) {
        AppUser user = new AppUser();
        user.setName(nameFromEmail(email, "Traveller"));
        user.setEmail(email);
        user.setPasswordHash(emailOwnership.randomPasswordHash());
        user.setRole(UserRole.CUSTOMER);
        user.setActive(true);
        user.setEmailVerified(true);
        return userRepository.save(user);
    }

    private String timingDummyHash() {
        String hash = timingDummyHash;
        if (hash == null) {
            hash = emailOwnership.randomPasswordHash();
            timingDummyHash = hash;
        }
        return hash;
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

    private record OtpLogin(AppUser user, boolean newUser) {
    }
}
