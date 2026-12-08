package com.travel.travelapp.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationFailureHandler;
import org.springframework.stereotype.Component;

/**
 * Runs when Google OAuth2 login fails (user cancelled, error, etc.).
 * Clears the auth cookie and redirects back to the login page with an error flag.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class OAuth2AuthenticationFailureHandler extends SimpleUrlAuthenticationFailureHandler {

    private final HttpCookieOAuth2AuthorizationRequestRepository cookieRepository;

    @Value("${app.oauth2.redirect-uri:/login}")
    private String redirectUri;

    @Override
    public void onAuthenticationFailure(HttpServletRequest request,
                                        HttpServletResponse response,
                                        AuthenticationException exception) throws IOException {
        log.warn("OAuth2 authentication failed: {}", exception.getMessage());
        cookieRepository.clearCookies(request, response);
        getRedirectStrategy().sendRedirect(request, response, redirectUri + "?error=" + errorFlag(exception));
    }

    static String errorFlag(AuthenticationException exception) {
        if (exception instanceof OAuth2AuthenticationException oauth
                && CustomOAuth2UserService.ADMIN_ACCOUNT_ERROR.equals(oauth.getError().getErrorCode())) {
            return CustomOAuth2UserService.ADMIN_ACCOUNT_ERROR;
        }
        return "oauth_failed";
    }
}
