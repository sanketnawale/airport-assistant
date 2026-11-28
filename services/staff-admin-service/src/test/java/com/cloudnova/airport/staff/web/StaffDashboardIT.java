package com.cloudnova.airport.staff.web;

import com.cloudnova.airport.contracts.platform.StaffRole;
import com.cloudnova.airport.staff.repo.AirportRepository;
import com.cloudnova.airport.staff.repo.AuditRecordRepository;
import com.cloudnova.airport.staff.repo.StaffMembershipRepository;
import com.cloudnova.airport.staff.repo.StaffUserRepository;
import com.cloudnova.airport.staff.service.AirportAdminService;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSSigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.util.UriComponentsBuilder;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.EnabledIfDockerAvailable;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfDockerAvailable
@SpringBootTest(properties = {
        "app.jwt-jwk-set-uri=http://localhost:18096/jwks",
        "app.internal-token=staff-test-token",
        "app.flight-service-url=http://localhost:18096",
        "app.oidc.client-id=staff-client",
        "app.oidc.client-secret=staff-secret",
        "app.oidc.issuer-uri=http://localhost:18096",
        "app.oidc.authorization-uri=http://localhost:18096/authorize",
        "app.oidc.token-uri=http://localhost:18096/token",
        "app.oidc.jwk-set-uri=http://localhost:18096/jwks",
        "app.oidc.user-info-uri=http://localhost:18096/userinfo",
        "server.servlet.session.cookie.secure=false"
})
class StaffDashboardIT {

    private static final String TENANT = "ams-demo";
    private static final String SUBJECT = "staff-viewer";
    private static final String ISSUER = "http://localhost:18096";
    private static final String CLIENT_ID = "staff-client";
    private static final String KEY_ID = "dashboard-test-key";
    private static final AtomicReference<String> LAST_QUERY = new AtomicReference<>();
    private static final AtomicReference<String> LAST_TOKEN = new AtomicReference<>();
    private static final AtomicReference<String> LAST_NONCE = new AtomicReference<>();
    private static RSAKey signingKey;
    private static String jwks;
    private static HttpServer flightService;

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer(
            DockerImageName.parse("postgres:17-alpine"));

    @Autowired
    WebApplicationContext context;

    MockMvc mvc;

    @Autowired
    AirportAdminService service;

    @Autowired
    AirportRepository airports;

    @Autowired
    StaffUserRepository users;

    @Autowired
    StaffMembershipRepository memberships;

    @Autowired
    AuditRecordRepository audit;

    @BeforeAll
    static void startFlightService() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair pair = generator.generateKeyPair();
        signingKey = new RSAKey.Builder((RSAPublicKey) pair.getPublic())
                .privateKey(pair.getPrivate())
                .keyID(KEY_ID)
                .algorithm(JWSAlgorithm.RS256)
                .build();
        RSAPublicKey publicKey = (RSAPublicKey) pair.getPublic();
        jwks = "{\"keys\":[{\"kty\":\"RSA\",\"kid\":\"" + KEY_ID + "\",\"use\":\"sig\","
                + "\"alg\":\"RS256\",\"n\":\"" + base64Url(publicKey.getModulus())
                + "\",\"e\":\"" + base64Url(publicKey.getPublicExponent()) + "\"}]}";

        flightService = HttpServer.create(new InetSocketAddress(18096), 0);
        flightService.createContext("/internal/flights", exchange -> {
            LAST_QUERY.set(exchange.getRequestURI().getRawQuery());
            LAST_TOKEN.set(exchange.getRequestHeaders().getFirst("X-Internal-Token"));
            respondJson(exchange, """
                    [{"operatingFlightNumber":"KL1234","direction":"DEPARTURE",
                      "scheduledDate":"2026-11-20","status":"SCHEDULED",
                      "freshness":"CURRENT","terminal":"1","gate":"D12",
                      "destinationIata":"BCN","originIata":null,
                      "retrievedAt":"2026-11-20T18:22:41Z"}]
                    """);
        });
        flightService.createContext("/jwks", exchange -> respondJson(exchange, jwks));
        flightService.createContext("/token", exchange -> respondJson(exchange, """
                {"access_token":"access-token","token_type":"Bearer","expires_in":300,
                 "id_token":"%s"}
                """.formatted(idToken())));
        flightService.createContext("/userinfo", exchange -> respondJson(exchange, """
                {"sub":"%s","name":"Staff Viewer"}
                """.formatted(SUBJECT)));
        flightService.start();
    }

    private static void respondJson(com.sun.net.httpserver.HttpExchange exchange, String json)
            throws java.io.IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }

    private static String idToken() {
        try {
            JWTClaimsSet claims = new JWTClaimsSet.Builder()
                    .issuer(ISSUER)
                    .subject(SUBJECT)
                    .audience(CLIENT_ID)
                    .issueTime(Date.from(Instant.now().minusSeconds(5)))
                    .expirationTime(Date.from(Instant.now().plusSeconds(300)))
                    .claim("nonce", LAST_NONCE.get())
                    .claim("azp", CLIENT_ID)
                    .build();
            SignedJWT jwt = new SignedJWT(
                    new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(KEY_ID).build(), claims);
            JWSSigner signer = new RSASSASigner(signingKey);
            jwt.sign(signer);
            return jwt.serialize();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String base64Url(BigInteger value) {
        byte[] bytes = value.toByteArray();
        if (bytes.length > 1 && bytes[0] == 0) {
            bytes = java.util.Arrays.copyOfRange(bytes, 1, bytes.length);
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String decodeQueryValue(String location, String name) {
        String raw = UriComponentsBuilder.fromUriString(location).build()
                .getQueryParams().getFirst(name);
        return raw == null ? null : URLDecoder.decode(raw, StandardCharsets.UTF_8);
    }

    @AfterAll
    static void stopFlightService() {
        if (flightService != null) {
            flightService.stop(0);
        }
    }

    @BeforeEach
    void cleanDatabase() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        LAST_QUERY.set(null);
        LAST_TOKEN.set(null);
        LAST_NONCE.set(null);
        audit.deleteAll();
        memberships.deleteAll();
        airports.deleteAll();
        users.deleteAll();
    }

    private static RequestPostProcessor login(String subject) {
        return oidcLogin().idToken(token -> token
                .subject(subject)
                .issuer("http://localhost:18096")
                .audience(List.of("staff-client"))
                .issuedAt(Instant.now().minusSeconds(10))
                .expiresAt(Instant.now().plusSeconds(300)));
    }

    private void seedViewer() {
        service.createAirport("bootstrap", TENANT, "AMS", "EHAM", "Schiphol");
        service.assignRole("bootstrap", TENANT, SUBJECT, StaffRole.VIEWER.name());
    }

    @Test
    void dashboardShowsOnlyTheMembersAirportAndUsesTheInternalServiceToken() throws Exception {
        seedViewer();
        service.createAirport("bootstrap", "rtm-demo", "RTM", "EHRD", "Rotterdam");

        mvc.perform(get("/dashboard").with(login(SUBJECT)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Schiphol")))
                .andExpect(content().string(containsString("KL1234")))
                .andExpect(content().string(containsString("D12")))
                .andExpect(content().string(containsString("name=\"_csrf\"")))
                .andExpect(content().string(not(containsString("Rotterdam"))))
                .andExpect(header().string("Content-Security-Policy",
                        containsString("frame-ancestors 'none'")));

        assertThat(LAST_QUERY.get())
                .contains("tenantId=" + TENANT)
                .doesNotContain("rtm-demo");
        assertThat(LAST_TOKEN.get()).isEqualTo("staff-test-token");
    }

    @Test
    void dashboardRequiresAuthenticationAndRedirectsToLogin() throws Exception {
        mvc.perform(get("/dashboard"))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", endsWith("/login")));
    }

    @Test
    void loginPageStartsTheAuthorizationCodeFlow() throws Exception {
        mvc.perform(get("/login"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("/oauth2/authorization/staff")));

        mvc.perform(get("/oauth2/authorization/staff"))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location",
                        containsString("http://localhost:18096/authorize")))
                .andExpect(header().string("Location", containsString("client_id=staff-client")))
                .andExpect(header().string("Location", containsString("response_type=code")))
                .andExpect(header().string("Location", containsString("scope=openid")));
    }

    @Test
    void authorizationCodeCallbackCreatesARealAuthenticatedSession() throws Exception {
        seedViewer();

        MvcResult start = mvc.perform(get("/oauth2/authorization/staff"))
                .andExpect(status().is3xxRedirection())
                .andReturn();
        String location = start.getResponse().getRedirectedUrl();
        String state = decodeQueryValue(location, "state");
        String nonce = decodeQueryValue(location, "nonce");
        LAST_NONCE.set(nonce);
        MockHttpSession session = (MockHttpSession) start.getRequest().getSession(false);
        assertThat(session).isNotNull();
        assertThat(state).isNotBlank();

        MvcResult callback = mvc.perform(get("/login/oauth2/code/staff")
                        .session(session)
                        .param("code", "test-code")
                        .param("state", state))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", endsWith("/dashboard")))
                .andReturn();

        MockHttpSession authenticated = (MockHttpSession) callback.getRequest().getSession(false);
        mvc.perform(get("/dashboard").session(authenticated))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("KL1234")))
                .andExpect(content().string(containsString("D12")));
    }

    @Test
    void aValidLoginWithoutMembershipGetsNoAirportData() throws Exception {
        mvc.perform(get("/dashboard").with(login("stranger")))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("Access denied")))
                .andExpect(content().string(not(containsString("KL1234"))));

        assertThat(LAST_QUERY.get()).isNull();
    }

    @Test
    void marketingMembershipDoesNotGrantFlightDashboardAccess() throws Exception {
        service.createAirport("bootstrap", TENANT, "AMS", "EHAM", "Schiphol");
        service.assignRole("bootstrap", TENANT, SUBJECT, StaffRole.MARKETING.name());

        mvc.perform(get("/dashboard").with(login(SUBJECT)))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("Access denied")));

        assertThat(LAST_QUERY.get()).isNull();
    }

    @Test
    void logoutRequiresCsrfAndInvalidatesTheSession() throws Exception {
        seedViewer();

        mvc.perform(post("/logout").with(login(SUBJECT)))
                .andExpect(status().isForbidden());

        mvc.perform(post("/logout").with(login(SUBJECT)).with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login?logout"));
    }
}
