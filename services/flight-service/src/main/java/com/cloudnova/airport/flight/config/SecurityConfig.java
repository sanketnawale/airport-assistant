package com.cloudnova.airport.flight.config;

import com.cloudnova.airport.contracts.platform.InternalAuth;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

/**
 * Flight-service is internal-only:
 * - deny by default,
 * - /actuator/health/** narrowly open for probes,
 * - /internal/** and non-health actuator endpoints require the internal
 *   service identity token,
 * - everything else is denied. There is no public API here and no ingress.
 */
@Configuration
public class SecurityConfig {

    @Bean
    public InternalTokenFilter internalTokenFilter(FlightProperties properties) {
        return new InternalTokenFilter(properties.getInternalToken());
    }

    @Bean
    public SecurityFilterChain flightSecurityFilterChain(HttpSecurity http,
                                                         InternalTokenFilter internalTokenFilter,
                                                         org.springframework.core.env.Environment env) throws Exception {
        boolean mockSourceProfile = java.util.Arrays.asList(env.getActiveProfiles()).contains("mocksource");
        http
                .csrf(csrf -> csrf.disable()) // no browser surface; token-authenticated internal API
                .addFilterBefore(internalTokenFilter, UsernamePasswordAuthenticationFilter.class)
                .authorizeHttpRequests(auth -> {
                    auth.requestMatchers("/actuator/health", "/actuator/health/**").permitAll();
                    // Container error dispatch must be reachable; the error page
                    // itself is configured not to leak messages or stack traces.
                    auth.requestMatchers("/error").permitAll();
                    if (mockSourceProfile) {
                        // Dev-only fake sources; must never be part of production profiles.
                        auth.requestMatchers("/mock/**").permitAll();
                    }
                    auth.requestMatchers("/internal/**", "/actuator/**").hasRole("INTERNAL");
                    auth.anyRequest().denyAll();
                });
        return http.build();
    }

    /**
     * Validates the internal service token and registers ROLE_INTERNAL.
     * Missing/invalid token results in an anonymous authentication which the
     * authorization rules reject.
     */
    static class InternalTokenFilter extends OncePerRequestFilter {

        private static final org.slf4j.Logger LOG =
                org.slf4j.LoggerFactory.getLogger(InternalTokenFilter.class);

        private final String configuredToken;

        InternalTokenFilter(String configuredToken) {
            this.configuredToken = configuredToken;
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request,
                                        HttpServletResponse response,
                                        FilterChain chain) throws ServletException, IOException {
            String supplied = request.getHeader(InternalAuth.HEADER);
            if (InternalAuth.matches(configuredToken, supplied)) {
                LOG.debug("Internal token accepted for {} {}", request.getMethod(), request.getRequestURI());
                Authentication auth = new AnonymousAuthenticationToken(
                        "internal", "internal-service",
                        AuthorityUtils.createAuthorityList("ROLE_INTERNAL"));
                SecurityContextHolder.getContext().setAuthentication(auth);
                try {
                    chain.doFilter(request, response);
                } finally {
                    SecurityContextHolder.clearContext();
                }
                return;
            }
            LOG.debug("Internal token missing or invalid for {} {} (header present: {})",
                    request.getMethod(), request.getRequestURI(), supplied != null);
            // No fake authentication: authorization rules will reject.
            chain.doFilter(request, response);
        }
    }
}
