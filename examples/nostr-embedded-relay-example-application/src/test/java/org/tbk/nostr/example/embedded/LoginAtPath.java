package org.tbk.nostr.example.embedded;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Only {@code test.login-at} needs a login.
 */
@TestConfiguration(proxyBeanMethods = false)
class LoginAtPath {
    @Bean
    @Order(0)
    SecurityFilterChain loginAtPath(HttpSecurity http, @Value("${test.login-at}") String path) {
        return http
                .securityMatcher("/**")
                .authorizeHttpRequests(authorize -> authorize
                        .requestMatchers(path).authenticated()
                        .anyRequest().permitAll())
                .httpBasic(Customizer.withDefaults())
                .build();
    }
}
