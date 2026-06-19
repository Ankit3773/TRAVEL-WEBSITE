package com.travel.travelapp.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * Standalone PasswordEncoder bean.
 *
 * <p>Kept out of {@link SecurityConfig} so that beans which depend on the
 * encoder (e.g. CustomOAuth2UserService) do not create a constructor-injection
 * cycle with SecurityConfig, which itself depends on those beans.
 */
@Configuration
public class PasswordEncoderConfig {

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
