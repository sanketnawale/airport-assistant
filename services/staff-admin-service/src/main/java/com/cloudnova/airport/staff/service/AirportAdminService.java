package com.cloudnova.airport.staff.service;

import com.cloudnova.airport.contracts.platform.StaffRole;
import com.cloudnova.airport.staff.domain.AirportEntity;
import com.cloudnova.airport.staff.domain.AuditRecordEntity;
import com.cloudnova.airport.staff.domain.StaffMembershipEntity;
import com.cloudnova.airport.staff.domain.StaffUserEntity;
import com.cloudnova.airport.staff.repo.AirportRepository;
import com.cloudnova.airport.staff.repo.AuditRecordRepository;
import com.cloudnova.airport.staff.repo.StaffMembershipRepository;
import com.cloudnova.airport.staff.repo.StaffUserRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Staff-facing airport administration. Every mutation writes an audit
 * record in the same transaction. Membership (subject -> tenant -> role) is
 * the authority for role and tenant checks: an airportId supplied by the
 * caller is never trusted by itself.
 */
@Service
public class AirportAdminService {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final AirportRepository airports;
    private final StaffUserRepository users;
    private final StaffMembershipRepository memberships;
    private final AuditRecordRepository audit;

    public AirportAdminService(AirportRepository airports,
                               StaffUserRepository users,
                               StaffMembershipRepository memberships,
                               AuditRecordRepository audit) {
        this.airports = airports;
        this.users = users;
        this.memberships = memberships;
        this.audit = audit;
    }

    public Optional<StaffUserEntity> userBySubject(String subject) {
        return users.findBySubject(subject);
    }

    public Optional<StaffMembershipEntity> membership(String subject, String tenantId) {
        return userBySubject(subject)
                .flatMap(u -> memberships.findByUserIdAndTenantId(u.getId(), tenantId));
    }

    public List<StaffMembershipEntity> membershipsOf(String subject) {
        return userBySubject(subject)
                .map(u -> memberships.findByUserId(u.getId()))
                .orElse(List.of());
    }

    public List<StaffMembershipEntity> membershipsFor(String subject, String requiredRole) {
        return membershipsOf(subject).stream()
                .filter(m -> grants(m.getRole(), requiredRole))
                .toList();
    }

    public void requireRole(String subject, String tenantId, String requiredRole) {
        var membership = membership(subject, tenantId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN,
                        "No membership for this airport"));
        if (!grants(membership.getRole(), requiredRole)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Insufficient role");
        }
    }

    /**
     * Role implication: AIRPORT_ADMIN may do anything in its airport,
     * OPERATIONS may do viewer-level reads, MARKETING is confined to its own
     * future campaign surface. Exact match always grants.
     */
    static boolean grants(String actualRole, String requiredRole) {
        if (requiredRole == null || actualRole == null) {
            return false;
        }
        if (actualRole.equals(requiredRole)) {
            return true;
        }
        if (actualRole.equals(StaffRole.AIRPORT_ADMIN.name())) {
            return true;
        }
        return requiredRole.equals(StaffRole.VIEWER.name())
                && actualRole.equals(StaffRole.OPERATIONS.name());
    }

    @Transactional
    public AirportEntity createAirport(String actorSubject, String tenantId, String iata,
                                       String icao, String name) {
        if (airports.findByTenantId(tenantId).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Airport exists");
        }
        AirportEntity e = new AirportEntity();
        e.setId(UUID.randomUUID());
        e.setTenantId(tenantId);
        e.setIata(iata);
        e.setIcao(icao);
        e.setName(name);
        AirportEntity saved = airports.save(e);
        record(actorSubject, tenantId, "AIRPORT_CREATED", Map.of("iata", iata));
        return saved;
    }

    public Optional<AirportEntity> airport(String tenantId) {
        return airports.findByTenantId(tenantId);
    }

    @Transactional
    public StaffMembershipEntity assignRole(String actorSubject, String tenantId,
                                            String targetSubject, String role) {
        StaffUserEntity target = users.findBySubject(targetSubject)
                .orElseGet(() -> {
                    StaffUserEntity u = new StaffUserEntity();
                    u.setId(UUID.randomUUID());
                    u.setSubject(targetSubject);
                    return users.save(u);
                });
        var existing = memberships.findByUserIdAndTenantId(target.getId(), tenantId);
        StaffMembershipEntity membership = existing.orElseGet(() -> {
            StaffMembershipEntity m = new StaffMembershipEntity();
            m.setId(UUID.randomUUID());
            m.setUserId(target.getId());
            m.setTenantId(tenantId);
            return m;
        });
        membership.setRole(role);
        StaffMembershipEntity saved = memberships.save(membership);
        record(actorSubject, tenantId, "ROLE_ASSIGNED", Map.of("role", role));
        return saved;
    }

    @Transactional
    public void record(String actorSubject, String tenantId, String action, Map<String, Object> detail) {
        AuditRecordEntity e = new AuditRecordEntity();
        e.setId(UUID.randomUUID());
        e.setTenantId(tenantId);
        e.setActorSubject(actorSubject);
        e.setAction(action);
        e.setDetail(JSON.writeValueAsString(detail));
        audit.save(e);
    }

    public List<AuditRecordEntity> auditTrail(String tenantId) {
        return audit.findByTenantIdOrderByCreatedAtDesc(tenantId);
    }
}
