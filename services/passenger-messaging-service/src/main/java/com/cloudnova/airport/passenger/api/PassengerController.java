package com.cloudnova.airport.passenger.api;

import com.cloudnova.airport.passenger.domain.PassengerEntity;
import com.cloudnova.airport.passenger.security.TenantAccess;
import com.cloudnova.airport.passenger.service.PassengerService;
import com.cloudnova.airport.passenger.service.SubscriptionService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Staff/operations-facing passenger management API. Every endpoint requires
 * an authenticated staff JWT (OPERATIONS or higher) and enforces airport
 * membership at the service layer via the JWT tenant claim - an airportId
 * supplied by the caller is never trusted by itself. Passenger records are
 * NEVER exposed through unauthenticated APIs.
 */
@RestController
@RequestMapping("/api/passengers")
public class PassengerController {

    private final PassengerService passengerService;
    private final SubscriptionService subscriptionService;

    public PassengerController(PassengerService passengerService, SubscriptionService subscriptionService) {
        this.passengerService = passengerService;
        this.subscriptionService = subscriptionService;
    }

    public record CreatePassengerRequest(
            @NotBlank @Pattern(regexp = "[a-z0-9-]{2,40}") String tenantId,
            String displayName,
            @Pattern(regexp = "[a-z]{2}(-[A-Z]{2})?") String language) {
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> create(@Valid @RequestBody CreatePassengerRequest request,
                                                      Authentication authentication) {
        TenantAccess.requireTenant(authentication, request.tenantId());
        PassengerEntity created = passengerService.create(request.tenantId(),
                request.displayName(), request.language() == null ? "en" : request.language());
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of(
                "id", created.getId().toString(),
                "tenantId", created.getTenantId(),
                "language", created.getLanguage()));
    }

    public record SubscribeRequest(
            @NotBlank @Pattern(regexp = "[a-z0-9-]{2,40}") String providerId,
            @NotBlank @Pattern(regexp = "[A-Z0-9]{2,8}\\d{1,5}") String operatingFlightNumber,
            @NotBlank @Pattern(regexp = "\\d{4}-\\d{2}-\\d{2}") String scheduledDate,
            @NotBlank @Pattern(regexp = "ARRIVAL|DEPARTURE") String direction) {
    }

    @PostMapping("/{id}/subscriptions")
    public ResponseEntity<Map<String, Object>> subscribe(@PathVariable UUID id,
                                                         @Valid @RequestBody SubscribeRequest request,
                                                         Authentication authentication) {
        PassengerEntity passenger = passengerService.get(id)
                .orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Passenger not found"));
        TenantAccess.requireTenant(authentication, passenger.getTenantId());
        var outcome = subscriptionService.subscribe(id, passenger.getTenantId(), request.providerId(),
                request.operatingFlightNumber(), request.scheduledDate(), request.direction());
        return ResponseEntity.status(outcome.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .body(Map.of(
                        "subscriptionId", outcome.subscription().getId().toString(),
                        "created", outcome.created(),
                        "snapshot", outcome.snapshot().snapshot()));
    }

    @GetMapping("/{id}/subscriptions")
    public ResponseEntity<List<Map<String, Object>>> list(@PathVariable UUID id,
                                                          Authentication authentication) {
        PassengerEntity passenger = passengerService.get(id)
                .orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Passenger not found"));
        TenantAccess.requireTenant(authentication, passenger.getTenantId());
        List<Map<String, Object>> out = subscriptionService.list(id).stream()
                .map(s -> Map.<String, Object>of(
                        "id", s.getId().toString(),
                        "operatingFlightNumber", s.getOperatingFlightNo(),
                        "scheduledDate", s.getScheduledDate().toString(),
                        "direction", s.getDirection(),
                        "providerId", s.getProviderId()))
                .toList();
        return ResponseEntity.ok(out);
    }
}
