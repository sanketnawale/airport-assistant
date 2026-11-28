package com.cloudnova.airport.staff.api;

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
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.EnabledIfDockerAvailable;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * HTTP-layer security verification against a real JWKS endpoint and real
 * PostgreSQL: JWT claims alone never grant access - the membership table is
 * the authority; service tokens cannot reach the staff API; audience and
 * expiry are enforced by the resource-server decoder.
 */
@EnabledIfDockerAvailable
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.jwt-jwk-set-uri=http://localhost:18097/jwks",
        "app.jwt-audience=airport-assistant",
        "app.internal-token=staff-test-token"
})
class StaffApiSecurityIT {

    private static final String TENANT = "ams-demo";
    private static final String AUDIENCE = "airport-assistant";
    private static final String KID = "test-key";

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer(
            DockerImageName.parse("postgres:17-alpine"));

    private static HttpServer jwksServer;
    private static RSAKey signingKey;

    @LocalServerPort
    int port;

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

    private RestClient rest;

    @BeforeAll
    static void startJwks() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair pair = generator.generateKeyPair();
        signingKey = new RSAKey.Builder((RSAPublicKey) pair.getPublic())
                .privateKey(pair.getPrivate())
                .keyID(KID)
                .algorithm(JWSAlgorithm.RS256)
                .build();

        RSAPublicKey publicKey = (RSAPublicKey) pair.getPublic();
        String jwks = "{\"keys\":[{\"kty\":\"RSA\",\"kid\":\"" + KID + "\",\"use\":\"sig\","
                + "\"alg\":\"RS256\",\"n\":\"" + base64Url(publicKey.getModulus())
                + "\",\"e\":\"" + base64Url(publicKey.getPublicExponent()) + "\"}]}";

        jwksServer = HttpServer.create(new InetSocketAddress(18097), 0);
        jwksServer.createContext("/jwks", exchange -> {
            byte[] body = jwks.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        jwksServer.start();
    }

    @AfterAll
    static void stopJwks() {
        if (jwksServer != null) {
            jwksServer.stop(0);
        }
    }

    private static String base64Url(BigInteger value) {
        byte[] bytes = value.toByteArray();
        if (bytes.length > 1 && bytes[0] == 0) {
            bytes = java.util.Arrays.copyOfRange(bytes, 1, bytes.length);
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    @BeforeEach
    void setUp() {
        rest = RestClient.builder()
                .baseUrl("http://localhost:" + port)
                .defaultStatusHandler(status -> status.value() >= 400, (request, response) -> {
                })
                .build();
        audit.deleteAll();
        memberships.deleteAll();
        airports.deleteAll();
        users.deleteAll();
    }

    private String token(String subject, String audience, Instant expiresAt, String role) {
        try {
            JWTClaimsSet claims = new JWTClaimsSet.Builder()
                    .subject(subject)
                    .audience(audience)
                    .claim("roles", List.of(role))
                    .expirationTime(Date.from(expiresAt))
                    .build();
            SignedJWT jwt = new SignedJWT(
                    new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(KID).build(), claims);
            JWSSigner signer = new RSASSASigner(signingKey);
            jwt.sign(signer);
            return jwt.serialize();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private String validToken(String subject) {
        return token(subject, AUDIENCE, Instant.now().plusSeconds(300), "AIRPORT_ADMIN");
    }

    private ResponseEntity<Void> post(String path, Object body, String bearer) {
        var request = rest.post().uri(path).contentType(MediaType.APPLICATION_JSON);
        if (bearer != null) {
            request = request.header("Authorization", "Bearer " + bearer);
        }
        return request.body(body).retrieve().toBodilessEntity();
    }

    private static Map<String, String> createAirportBody() {
        return Map.of("tenantId", TENANT, "iata", "AMS", "icao", "EHAM", "name", "Schiphol");
    }

    @Test
    void internalServiceTokenCannotAccessStaffApi() {
        ResponseEntity<Void> response = rest.post()
                .uri("/api/airports")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Internal-Token", "staff-test-token")
                .body(createAirportBody())
                .retrieve().toBodilessEntity();
        assertThat(response.getStatusCode().value()).isEqualTo(401);
    }

    @Test
    void jwtWithoutMembershipIsForbiddenEvenWithAdminLikeClaims() {
        // No membership row exists for this subject.
        ResponseEntity<Void> response = post("/api/airports", createAirportBody(), validToken("stranger"));
        assertThat(response.getStatusCode().value()).isEqualTo(403);
    }

    @Test
    void membershipIsRequiredAuthorityForAdminOperations() {
        service.assignRole("bootstrap", TENANT, "admin-1", StaffRole.AIRPORT_ADMIN.name());

        ResponseEntity<Void> created = post("/api/airports", createAirportBody(), validToken("admin-1"));
        assertThat(created.getStatusCode().value()).isEqualTo(201);

        ResponseEntity<String> auditTrail = rest.get()
                .uri(uri -> uri.path("/api/audit").queryParam("tenantId", TENANT).build())
                .header("Authorization", "Bearer " + validToken("admin-1"))
                .retrieve().toEntity(String.class);
        assertThat(auditTrail.getStatusCode().value()).isEqualTo(200);
        assertThat(auditTrail.getBody()).contains("AIRPORT_CREATED");
    }

    @Test
    void viewerCannotAssignRoles() {
        service.assignRole("bootstrap", TENANT, "viewer-1", StaffRole.VIEWER.name());
        ResponseEntity<Void> response = post("/api/staff/memberships", Map.of(
                "tenantId", TENANT,
                "targetSubject", "someone",
                "role", "AIRPORT_ADMIN"), validToken("viewer-1"));
        assertThat(response.getStatusCode().value()).isEqualTo(403);
    }

    @Test
    void crossTenantAdminIsDenied() {
        service.assignRole("bootstrap", TENANT, "admin-1", StaffRole.AIRPORT_ADMIN.name());
        ResponseEntity<Void> response = post("/api/airports", Map.of(
                "tenantId", "rtm-demo", "iata", "RTM", "icao", "EHRD", "name", "Rotterdam"), validToken("admin-1"));
        assertThat(response.getStatusCode().value()).isEqualTo(403);
    }

    @Test
    void wrongAudienceIsRejected() {
        String wrongAudience = token("admin-1", "another-api", Instant.now().plusSeconds(300), "AIRPORT_ADMIN");
        ResponseEntity<Void> response = post("/api/airports", createAirportBody(), wrongAudience);
        assertThat(response.getStatusCode().value()).isEqualTo(401);
    }

    @Test
    void expiredTokenIsRejected() {
        String expired = token("admin-1", AUDIENCE, Instant.now().minusSeconds(60), "AIRPORT_ADMIN");
        ResponseEntity<Void> response = post("/api/airports", createAirportBody(), expired);
        assertThat(response.getStatusCode().value()).isEqualTo(401);
    }

    @Test
    void browserDashboardHasNoFallbackLoginWithoutOidcConfiguration() {
        ResponseEntity<String> login = rest.get()
                .uri("/login")
                .retrieve()
                .toEntity(String.class);
        assertThat(login.getStatusCode().value()).isEqualTo(200);
        assertThat(login.getBody()).contains("single sign-on is not configured");

        ResponseEntity<Void> dashboard = rest.get()
                .uri("/dashboard")
                .retrieve()
                .toBodilessEntity();
        assertThat(dashboard.getStatusCode().value()).isEqualTo(403);
    }
}
