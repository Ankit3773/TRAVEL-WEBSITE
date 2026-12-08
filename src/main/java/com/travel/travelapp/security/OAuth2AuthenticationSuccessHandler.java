package com.travel.travelapp.security;

import com.travel.travelapp.entity.AppUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationSuccessHandler;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Runs after successful Google OAuth2 login.
 * Generates a JWT and redirects the browser to the frontend with the token
 * appended as a short-lived query parameter.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class OAuth2AuthenticationSuccessHandler extends SimpleUrlAuthenticationSuccessHandler {

    private final JwtService jwtService;
    private final HttpCookieOAuth2AuthorizationRequestRepository cookieRepository;

    @Value("${app.oauth2.redirect-uri:/login}")
    private String redirectUri;

    @Override
    public void onAuthenticationSuccess(HttpServletRequest request,
                                        HttpServletResponse response,
                                        Authentication authentication) throws IOException {

        OAuth2AppUserPrincipal principal = (OAuth2AppUserPrincipal) authentication.getPrincipal();
        AppUser user = principal.getAppUser();

        if (!Boolean.TRUE.equals(user.getActive())) {
            log.warn("Inactive Google user attempted login: {}", user.getEmail());
            cookieRepository.clearCookies(request, response);
            response.sendRedirect(redirectUri + "?error=account_inactive");
            return;
        }

        String token = jwtService.generateToken(user);

        // TODO: The JWT in the URL can leak through browser history, logs and the Referer header.
        // Replace it with a one-time code: redirect with ?code=<random, single-use, ~60 s TTL>
        // and have the frontend exchange it for the JWT via a POST endpoint.
        String target = UriComponentsBuilder.fromUriString(redirectUri)
                .queryParam("token", URLEncoder.encode(token, StandardCharsets.UTF_8))
                .build().toUriString();

        log.info("OAuth2 success — redirecting userId={} to frontend", user.getId());
        cookieRepository.clearCookies(request, response);
        clearAuthenticationAttributes(request);
        getRedirectStrategy().sendRedirect(request, response, target);
    }
}
