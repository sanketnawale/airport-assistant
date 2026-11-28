package com.cloudnova.airport.staff.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;

import java.util.Collections;
import java.util.Iterator;

@Configuration
public class StaffOidcClientConfig {

    public static final String REGISTRATION_ID = "staff";

    @Bean
    public ClientRegistrationRepository staffClientRegistrationRepository(StaffProperties properties) {
        StaffProperties.Oidc oidc = properties.getOidc();
        if (!oidc.isConfigured()) {
            return new EmptyClientRegistrationRepository();
        }
        ClientRegistration.Builder builder = ClientRegistration.withRegistrationId(REGISTRATION_ID)
                .clientId(oidc.getClientId())
                .clientSecret(oidc.getClientSecret())
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("{baseUrl}/login/oauth2/code/" + REGISTRATION_ID)
                .scope("openid", "profile", "email")
                .issuerUri(oidc.getIssuerUri())
                .authorizationUri(oidc.getAuthorizationUri())
                .tokenUri(oidc.getTokenUri())
                .jwkSetUri(oidc.getJwkSetUri())
                .userNameAttributeName("sub")
                .clientName("Staff sign in");
        if (oidc.getUserInfoUri() != null && !oidc.getUserInfoUri().isBlank()) {
            builder.userInfoUri(oidc.getUserInfoUri());
        }
        return new InMemoryClientRegistrationRepository(builder.build());
    }

    private static final class EmptyClientRegistrationRepository
            implements ClientRegistrationRepository, Iterable<ClientRegistration> {

        @Override
        public ClientRegistration findByRegistrationId(String registrationId) {
            return null;
        }

        @Override
        public Iterator<ClientRegistration> iterator() {
            return Collections.emptyIterator();
        }
    }
}
