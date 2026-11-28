package com.cloudnova.airport.staff.config;

import com.cloudnova.airport.contracts.platform.InternalAuth;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtDecoders;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Staff security has two boundaries: the bearer-token API and the browser
 * dashboard. The browser chain uses the authorization-code flow, stores
 * tokens server-side in the HTTP session and requires CSRF for state changes.
 * Authorization is still resolved from the membership table for every read.
 */
@Configuration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class StaffSecurityConfig {

    @Bean
    public InternalTokenFilter internalTokenFilter(StaffProperties properties) {
        return new InternalTokenFilter(properties.getInternalToken());
    }

    @Bean
    public JwtDecoder jwtDecoder(StaffProperties properties) {
        String jwkSetUri = firstNonBlank(properties.getJwtJwkSetUri(), env("JWT_JWK_SET_URI"));
        String issuerUri = firstNonBlank(properties.getJwtIssuer(), env("JWT_ISSUER_URI"));
        if (jwkSetUri.isBlank() && issuerUri.isBlank()) {
            throw new IllegalStateException(
                    "JWT_JWK_SET_URI or JWT_ISSUER_URI must point at the external OIDC provider");
        }
        NimbusJwtDecoder decoder;
        if (jwkSetUri.isBlank()) {
            decoder = JwtDecoders.fromIssuerLocation(issuerUri);
        } else {
            decoder = NimbusJwtDecoder.withJwkSetUri(jwkSetUri)
                    .jwsAlgorithm(SignatureAlgorithm.RS256)
                    .build();
        }
        List<OAuth2TokenValidator<Jwt>> validators = new ArrayList<>();
        validators.add(issuerUri.isBlank()
                ? JwtValidators.createDefault()
                : JwtValidators.createDefaultWithIssuer(issuerUri));
        validators.add(new JwtClaimValidator<List<Object>>("aud",
                aud -> aud != null && aud.stream().map(String::valueOf)
                        .anyMatch(a -> a.equals(properties.getJwtAudience()))));
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(validators));
        return decoder;
    }

    private static String env(String name) {
        String value = System.getenv(name);
        return value == null ? "" : value.trim();
    }

    private static String firstNonBlank(String primary, String fallback) {
        return primary != null && !primary.isBlank() ? primary.trim() : fallback;
    }

    @Bean
    public Converter<Jwt, ? extends AbstractAuthenticationToken> jwtAuthenticationConverter() {
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(jwt -> {
            Object roles = jwt.getClaims().get("roles");
            List<String> roleList = roles instanceof List<?> list
                    ? list.stream().map(String::valueOf).toList() : List.of();
            return roleList.stream()
                    .map(r -> "ROLE_" + r.trim().toUpperCase())
                    .map(AuthorityUtils::createAuthorityList)
                    .flatMap(List::stream)
                    .collect(Collectors.toList());
        });
        return converter;
    }

    @Bean
    @Order(1)
    public SecurityFilterChain staffApiSecurityFilterChain(
            HttpSecurity http,
            InternalTokenFilter internalTokenFilter,
            JwtDecoder decoder,
            Converter<Jwt, ? extends AbstractAuthenticationToken> converter) throws Exception {
        http
                .securityMatcher("/api/**", "/internal/**", "/actuator/**",
                        "/v3/api-docs/**", "/swagger-ui/**")
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(
                        org.springframework.security.config.http.SessionCreationPolicy.STATELESS))
                .addFilterBefore(internalTokenFilter, UsernamePasswordAuthenticationFilter.class)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                        .requestMatchers("/error").permitAll()
                        .requestMatchers("/internal/**", "/actuator/**",
                                "/v3/api-docs/**", "/swagger-ui/**").hasRole("INTERNAL")
                        .requestMatchers("/api/**").hasAnyRole(
                                "VIEWER", "OPERATIONS", "MARKETING", "AIRPORT_ADMIN")
                        .anyRequest().denyAll())
                .oauth2ResourceServer(oauth2 -> oauth2
                        .jwt(jwt -> jwt.decoder(decoder).jwtAuthenticationConverter(converter)));
        return http.build();
    }

    @Bean
    @Order(2)
    public SecurityFilterChain staffBrowserSecurityFilterChain(
            HttpSecurity http,
            ClientRegistrationRepository registrations) throws Exception {
        http
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/login", "/oauth2/**", "/login/oauth2/**",
                                "/css/**", "/error").permitAll()
                        .requestMatchers("/", "/dashboard").authenticated()
                        .anyRequest().denyAll())
                .headers(headers -> headers
                        .contentSecurityPolicy(csp -> csp.policyDirectives(
                                "default-src 'self'; style-src 'self'; img-src 'self' data:; "
                                        + "form-action 'self'; frame-ancestors 'none'; base-uri 'self'"))
                        .frameOptions(frame -> frame.deny())
                        .referrerPolicy(referrer -> referrer.policy(
                                ReferrerPolicyHeaderWriter.ReferrerPolicy.NO_REFERRER)))
                .logout(logout -> logout
                        .logoutSuccessUrl("/login?logout")
                        .invalidateHttpSession(true)
                        .deleteCookies("STAFFSESSION"));
        if (registrations.findByRegistrationId(StaffOidcClientConfig.REGISTRATION_ID) != null) {
            http.oauth2Login(login -> login
                    .loginPage("/login")
                    .defaultSuccessUrl("/dashboard", true));
        }
        return http.build();
    }

    static class InternalTokenFilter extends OncePerRequestFilter {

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
            chain.doFilter(request, response);
        }
    }
}
