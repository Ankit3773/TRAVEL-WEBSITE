package com.travel.travelapp.controller;

import com.travel.travelapp.dto.AdminSetupStatusResponse;
import com.travel.travelapp.dto.AuthResponse;
import com.travel.travelapp.dto.FirstAdminSetupRequest;
import com.travel.travelapp.dto.ForgotPasswordRequest;
import com.travel.travelapp.dto.ForgotPasswordResponse;
import com.travel.travelapp.dto.GoogleAuthRequest;
import com.travel.travelapp.dto.LoginRequest;
import com.travel.travelapp.dto.MessageResponse;
import com.travel.travelapp.dto.OtpRequest;
import com.travel.travelapp.dto.OtpRequestResponse;
import com.travel.travelapp.dto.OtpVerifyRequest;
import com.travel.travelapp.dto.ResetPasswordRequest;
import com.travel.travelapp.dto.UpdateProfileRequest;
import com.travel.travelapp.exception.GoneException;
import com.travel.travelapp.service.AuthRateLimiter;
import com.travel.travelapp.service.AuthService;
import com.travel.travelapp.service.OtpService;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
@Tag(name = "Auth")
public class AuthController {

    private final AuthService authService;
    private final OtpService otpService;
    private final AuthRateLimiter rateLimiter;

    /**
     * Password sign-up is closed: it let anyone claim an email address they don't own.
     * New customers get an account the first time they verify an email code.
     */
    @PostMapping("/register")
    public void register() {
        throw new GoneException("Sign up with an email code instead");
    }

    @PostMapping("/login")
    public AuthResponse login(@Valid @RequestBody LoginRequest request, HttpServletRequest httpRequest) {
        return authService.login(request, httpRequest.getRemoteAddr());
    }

    /** Sends a 6-digit login code. Same response whether or not an account exists. */
    @PostMapping("/otp/request")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public OtpRequestResponse requestOtp(@Valid @RequestBody OtpRequest request, HttpServletRequest httpRequest) {
        return otpService.requestCode(
                request.getChannel(), request.getDestination(), request.getCaptchaToken(), httpRequest.getRemoteAddr());
    }

    /** Checks the code; logs in, creating a customer account on first use. */
    @PostMapping("/otp/verify")
    public AuthResponse verifyOtp(@Valid @RequestBody OtpVerifyRequest request, HttpServletRequest httpRequest) {
        rateLimiter.acquireOtpVerifyForIp(httpRequest.getRemoteAddr());
        return authService.loginWithOtp(request.getChallengeId(), request.getCode());
    }

    /** Authenticated (see SecurityConfig). Used by the "What should we call you?" step. */
    @PatchMapping("/profile")
    public AuthResponse updateProfile(@Valid @RequestBody UpdateProfileRequest request, Authentication authentication) {
        return authService.updateProfileName(authentication.getName(), request.getName());
    }

    @GetMapping("/admin-setup-status")
    public AdminSetupStatusResponse adminSetupStatus() {
        return authService.getAdminSetupStatus();
    }

    @PostMapping("/setup-first-admin")
    @ResponseStatus(HttpStatus.CREATED)
    public AuthResponse setupFirstAdmin(@Valid @RequestBody FirstAdminSetupRequest request) {
        return authService.createFirstAdmin(request);
    }

    @PostMapping("/google")
    public AuthResponse google(@Valid @RequestBody GoogleAuthRequest request) {
        return authService.authenticateWithGoogle(request.getCredential());
    }

    @PostMapping("/forgot-password")
    public ForgotPasswordResponse forgotPassword(@Valid @RequestBody ForgotPasswordRequest request) {
        return authService.forgotPassword(request);
    }

    @PostMapping("/reset-password")
    public MessageResponse resetPassword(@Valid @RequestBody ResetPasswordRequest request) {
        return authService.resetPassword(request);
    }
}
