package com.cloudnova.airport.staff.service;

import com.cloudnova.airport.contracts.platform.StaffRole;
import com.cloudnova.airport.staff.domain.AuditRecordEntity;
import com.cloudnova.airport.staff.repo.AuditRecordRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.EnabledIfDockerAvailable;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Service-level integration tests against real PostgreSQL (Testcontainers).
 * Membership table is the authority for role checks; every mutation writes
 * an audit record. Skipped automatically when no Docker is available.
 */
@EnabledIfDockerAvailable
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "app.jwt-jwk-set-uri=http://localhost:19999/jwks"
})
class StaffAdminIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer(
            DockerImageName.parse("postgres:17-alpine"));

    @Autowired
    AirportAdminService service;

    @Autowired
    AuditRecordRepository audit;

    @Test
    void creatingAirportWritesAuditRecordInSameTransaction() {
        service.createAirport("admin-1", "airport-b", "RTM", "EHRD", "Rotterdam The Hague");
        List<AuditRecordEntity> records = audit.findByTenantIdOrderByCreatedAtDesc("airport-b");
        assertThat(records).isNotEmpty();
        assertThat(records.get(0).getAction()).isEqualTo("AIRPORT_CREATED");
        assertThat(records.get(0).getActorSubject()).isEqualTo("admin-1");
    }

    @Test
    void roleChecksComeFromMembershipTableOnly() {
        service.createAirport("admin-2", "airport-c", "EIN", "EHEH", "Eindhoven");
        service.assignRole("admin-2", "airport-c", "ops-1", StaffRole.OPERATIONS.name());

        // Member with the expected role passes.
        service.requireRole("ops-1", "airport-c", StaffRole.OPERATIONS.name());
        // Member with a different role is rejected.
        assertThatThrownBy(() -> service.requireRole("ops-1", "airport-c",
                StaffRole.AIRPORT_ADMIN.name()))
                .isInstanceOf(ResponseStatusException.class);
        // Non-member is rejected.
        assertThatThrownBy(() -> service.requireRole("stranger", "airport-c",
                StaffRole.VIEWER.name()))
                .isInstanceOf(ResponseStatusException.class);
        // Cross-airport access is rejected even for a known subject.
        assertThatThrownBy(() -> service.requireRole("ops-1", "airport-b",
                StaffRole.VIEWER.name()))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void roleAssignmentIsIdempotentReplacingTheRole() {
        service.createAirport("admin-3", "airport-d", "GRQ", "EHGG", "Groningen");
        service.assignRole("admin-3", "airport-d", "viewer-1", StaffRole.VIEWER.name());
        service.assignRole("admin-3", "airport-d", "viewer-1", StaffRole.MARKETING.name());
        var membership = service.membership("viewer-1", "airport-d").orElseThrow();
        assertThat(membership.getRole()).isEqualTo(StaffRole.MARKETING.name());
        assertThat(service.membershipsOf("viewer-1")).hasSize(1);
    }
}
