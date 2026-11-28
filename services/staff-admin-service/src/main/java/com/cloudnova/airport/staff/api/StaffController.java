package com.cloudnova.airport.staff.api;

import com.cloudnova.airport.contracts.platform.StaffRole;
import com.cloudnova.airport.staff.domain.AirportEntity;
import com.cloudnova.airport.staff.domain.StaffMembershipEntity;
import com.cloudnova.airport.staff.service.AirportAdminService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Staff API foundation. Subject comes only from the validated JWT; roles and
 * airport membership are resolved from the membership table. Announcements
 * and campaigns are NOT implemented in Phase 1 (see docs/backlog.md); the
 * MARKETING role is already enforced-ready for them.
 */
@RestController
@RequestMapping("/api")
public class StaffController {

    private final AirportAdminService service;

    public StaffController(AirportAdminService service) {
        this.service = service;
    }

    private String subject(Authentication authentication) {
        if (authentication instanceof JwtAuthenticationToken token) {
            return token.getToken().getSubject();
        }
        throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.UNAUTHORIZED);
    }

    @GetMapping("/me")
    public ResponseEntity<Map<String, Object>> me(Authentication authentication) {
        String subject = subject(authentication);
        List<Map<String, Object>> memberships = service.membershipsOf(subject).stream()
                .map(m -> Map.<String, Object>of("tenantId", m.getTenantId(), "role", m.getRole()))
                .toList();
        return ResponseEntity.ok(Map.of(
                "subject", subject,
                "memberships", memberships));
    }

    public record CreateAirportRequest(
            @NotBlank @Pattern(regexp = "[a-z0-9-]{2,40}") String tenantId,
            @NotBlank @Pattern(regexp = "[A-Z]{3}") String iata,
            @Pattern(regexp = "[A-Z]{4}") String icao,
            @NotBlank String name) {
    }

    @PostMapping("/airports")
    public ResponseEntity<Map<String, Object>> createAirport(@Valid @RequestBody CreateAirportRequest request,
                                                             Authentication authentication) {
        String actor = subject(authentication);
        service.requireRole(actor, request.tenantId(), StaffRole.AIRPORT_ADMIN.name());
        AirportEntity created = service.createAirport(actor, request.tenantId(), request.iata(),
                request.icao(), request.name());
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of(
                "tenantId", created.getTenantId(),
                "iata", created.getIata(),
                "name", created.getName()));
    }

    @GetMapping("/airports/{tenantId}")
    public ResponseEntity<Map<String, Object>> getAirport(@PathVariable String tenantId,
                                                          Authentication authentication) {
        String actor = subject(authentication);
        service.requireRole(actor, tenantId, StaffRole.VIEWER.name());
        Optional<AirportEntity> airport = service.airport(tenantId);
        if (airport.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        AirportEntity a = airport.get();
        return ResponseEntity.ok(Map.of(
                "tenantId", a.getTenantId(),
                "iata", a.getIata(),
                "icao", a.getIcao() == null ? "" : a.getIcao(),
                "name", a.getName()));
    }

    public record AssignRoleRequest(
            @NotBlank @Pattern(regexp = "[a-z0-9-]{2,40}") String tenantId,
            @NotBlank String targetSubject,
            @NotBlank @Pattern(regexp = "VIEWER|OPERATIONS|MARKETING|AIRPORT_ADMIN") String role) {
    }

    @PostMapping("/staff/memberships")
    public ResponseEntity<Map<String, Object>> assignRole(@Valid @RequestBody AssignRoleRequest request,
                                                          Authentication authentication) {
        String actor = subject(authentication);
        service.requireRole(actor, request.tenantId(), StaffRole.AIRPORT_ADMIN.name());
        StaffMembershipEntity membership = service.assignRole(actor, request.tenantId(),
                request.targetSubject(), request.role());
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of(
                "tenantId", membership.getTenantId(),
                "role", membership.getRole()));
    }

    @GetMapping("/audit")
    public ResponseEntity<List<Map<String, Object>>> audit(
            @org.springframework.web.bind.annotation.RequestParam String tenantId,
            Authentication authentication) {
        String actor = subject(authentication);
        service.requireRole(actor, tenantId, StaffRole.VIEWER.name());
        List<Map<String, Object>> out = service.auditTrail(tenantId).stream()
                .map(r -> Map.<String, Object>of(
                        "id", r.getId().toString(),
                        "action", r.getAction(),
                        "actorSubject", r.getActorSubject(),
                        "createdAt", r.getCreatedAt().toString()))
                .toList();
        return ResponseEntity.ok(out);
    }
}
