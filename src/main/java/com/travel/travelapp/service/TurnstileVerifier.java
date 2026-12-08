package com.travel.travelapp.service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.travel.travelapp.exception.BadRequestException;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

/**
 * Server-side check of a Cloudflare Turnstile token (siteverify). Fails closed:
 * a timeout, an error, success=false or a hostname that is not ours rejects the request.
 * The secret key and the token are never logged.
 */
@Component
@Slf4j
public class TurnstileVerifier {

    static final String SITEVERIFY_URL = "https://challenges.cloudflare.com/turnstile/v0/siteverify";
    static final String FAILURE_MESSAGE = "Verification failed, try again";
    private static final int MAX_TOKEN_LENGTH = 2048;
    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private final RestClient restClient;
    private final boolean active;
    private final String siteKey;
    private final String secretKey;
    private final String expectedHostname;

    @Autowired
    public TurnstileVerifier(
            @Value("${app.captcha.enabled:false}") boolean captchaEnabled,
            @Value("${app.captcha.turnstile.site-key:}") String siteKey,
            @Value("${app.captcha.turnstile.secret-key:}") String secretKey,
            @Value("${app.captcha.turnstile.expected-hostname:}") String expectedHostname,
            @Value("${app.site.url:https://narayantravels.duckdns.org}") String siteUrl) {
        this(RestClient.builder().requestFactory(timeoutRequestFactory()),
                captchaEnabled, siteKey, secretKey, expectedHostname, siteUrl);
    }

    TurnstileVerifier(RestClient.Builder restClientBuilder, boolean captchaEnabled, String siteKey,
                      String secretKey, String expectedHostname, String siteUrl) {
        this.restClient = restClientBuilder.build();
        this.siteKey = trim(siteKey);
        this.secretKey = trim(secretKey);
        this.expectedHostname = StringUtils.hasText(expectedHostname)
                ? expectedHostname.trim().toLowerCase()
                : hostOf(siteUrl);
        boolean keysPresent = !this.siteKey.isEmpty() && !this.secretKey.isEmpty();
        this.active = captchaEnabled && keysPresent;

        if (captchaEnabled && !keysPresent) {
            log.warn("Turnstile is enabled but TURNSTILE_SITE_KEY and TURNSTILE_SECRET_KEY are not both set: bot check is OFF");
        } else if (active) {
            log.info("Turnstile bot check is ON (expected hostname: {})", this.expectedHostname);
        }
    }

    public boolean isActive() {
        return active;
    }

    /** The public site key for the browser, or "" when the bot check is off. */
    public String publicSiteKey() {
        return active ? siteKey : "";
    }

    /** Throws {@link BadRequestException} unless Cloudflare confirms the token for our hostname. */
    public void verify(String token, String remoteIp) {
        if (!active) {
            return;
        }
        if (!StringUtils.hasText(token) || token.length() > MAX_TOKEN_LENGTH) {
            log.info("Turnstile token missing or too long");
            throw new BadRequestException(FAILURE_MESSAGE);
        }

        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("secret", secretKey);
        form.add("response", token);
        if (StringUtils.hasText(remoteIp)) {
            form.add("remoteip", remoteIp);
        }

        SiteverifyResponse result;
        try {
            result = restClient.post()
                    .uri(SITEVERIFY_URL)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .body(SiteverifyResponse.class);
        } catch (RuntimeException ex) {
            log.warn("Turnstile siteverify call failed: {}", ex.getClass().getSimpleName());
            throw new BadRequestException(FAILURE_MESSAGE);
        }

        if (result == null || !Boolean.TRUE.equals(result.success())) {
            log.info("Turnstile rejected the token: errorCodes={}", result == null ? "no body" : result.errorCodes());
            throw new BadRequestException(FAILURE_MESSAGE);
        }
        if (expectedHostname.isEmpty() || !expectedHostname.equalsIgnoreCase(result.hostname())) {
            log.warn("Turnstile hostname mismatch: got {}, expected {}", result.hostname(), expectedHostname);
            throw new BadRequestException(FAILURE_MESSAGE);
        }
    }

    private static SimpleClientHttpRequestFactory timeoutRequestFactory() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(TIMEOUT);
        factory.setReadTimeout(TIMEOUT);
        return factory;
    }

    private static String hostOf(String url) {
        try {
            String host = URI.create(trim(url)).getHost();
            return host == null ? "" : host.toLowerCase();
        } catch (IllegalArgumentException ex) {
            return "";
        }
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record SiteverifyResponse(
            Boolean success,
            String hostname,
            @JsonProperty("error-codes") List<String> errorCodes) {
    }
}
