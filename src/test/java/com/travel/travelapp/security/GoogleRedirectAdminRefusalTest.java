package com.travel.travelapp.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.travel.travelapp.entity.AppUser;
import com.travel.travelapp.entity.UserRole;
import com.travel.travelapp.repository.UserRepository;
import com.travel.travelapp.service.EmailOwnershipService;
import com.travel.travelapp.service.EmailService;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;

/** The Google redirect flow (/oauth2/authorization/google) must never sign in an admin. */
class GoogleRedirectAdminRefusalTest {

    private final UserRepository users = mock(UserRepository.class);
    private final EmailOwnershipService emailOwnership = mock(EmailOwnershipService.class);
    private final CustomOAuth2UserService service =
            new CustomOAuth2UserService(users, emailOwnership, mock(EmailService.class));

    @Test
    void adminFoundByEmailIsRefusedAndNotLinked() {
        AppUser admin = admin();
        when(users.findByGoogleId("g-1")).thenReturn(Optional.empty());
        when(users.findByEmailIgnoreCase("boss@example.com")).thenReturn(Optional.of(admin));

        assertThatThrownBy(() -> service.resolveUser("g-1", "boss@example.com", "Boss", null))
                .isInstanceOf(OAuth2AuthenticationException.class)
                .satisfies(e -> assertThat(((OAuth2AuthenticationException) e).getError().getErrorCode())
                        .isEqualTo(CustomOAuth2UserService.ADMIN_ACCOUNT_ERROR));

        assertThat(admin.getGoogleId()).isNull();
        verify(users, never()).save(any());
        verify(emailOwnership, never()).confirmOwnership(any());
    }

    @Test
    void adminAlreadyLinkedToGoogleIsRefused() {
        AppUser admin = admin();
        admin.setGoogleId("g-2");
        when(users.findByGoogleId("g-2")).thenReturn(Optional.of(admin));

        assertThatThrownBy(() -> service.resolveUser("g-2", "boss@example.com", "Boss", "https://pic"))
                .isInstanceOf(OAuth2AuthenticationException.class);
        verify(users, never()).save(any());
    }

    @Test
    void failureHandlerSendsAdminsAClearErrorFlag() {
        assertThat(OAuth2AuthenticationFailureHandler.errorFlag(
                new OAuth2AuthenticationException(new OAuth2Error(CustomOAuth2UserService.ADMIN_ACCOUNT_ERROR))))
                .isEqualTo("admin_account");
        assertThat(OAuth2AuthenticationFailureHandler.errorFlag(
                new OAuth2AuthenticationException(new OAuth2Error("access_denied"))))
                .isEqualTo("oauth_failed");
        assertThat(OAuth2AuthenticationFailureHandler.errorFlag(new BadCredentialsException("x")))
                .isEqualTo("oauth_failed");
    }

    private static AppUser admin() {
        AppUser user = new AppUser();
        user.setId(7L);
        user.setEmail("boss@example.com");
        user.setRole(UserRole.ADMIN);
        user.setActive(true);
        user.setEmailVerified(true);
        return user;
    }
}
