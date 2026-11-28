package com.cloudnova.airport.flight.api;

import com.cloudnova.airport.flight.repo.FlightOccurrenceRepository;
import com.cloudnova.airport.flight.service.FlightSearchService;
import com.cloudnova.airport.flight.service.InternalViews;
import com.cloudnova.airport.flight.service.SubscriptionCoordinator;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * Internal API, reachable only inside the cluster and only with the internal
 * service identity token. The passenger-messaging-service registers shared
 * tracking here; see docs/architecture.md.
 */
@RestController
@RequestMapping("/internal")
@Validated
public class InternalFlightController {

    private final SubscriptionCoordinator coordinator;
    private final FlightSearchService searchService;
    private final FlightOccurrenceRepository occurrences;

    public InternalFlightController(SubscriptionCoordinator coordinator,
                                    FlightSearchService searchService,
                                    FlightOccurrenceRepository occurrences) {
        this.coordinator = coordinator;
        this.searchService = searchService;
        this.occurrences = occurrences;
    }

    @GetMapping("/flights")
    public ResponseEntity<List<Map<String, Object>>> recentFlights(
            @RequestParam @Pattern(regexp = "[a-z0-9-]{2,40}") String tenantId,
            @RequestParam(defaultValue = "25") @Min(1) @Max(50) int limit) {
        List<Map<String, Object>> flights = occurrences
                .findByTenantIdOrderByRetrievedAtDesc(tenantId, PageRequest.of(0, limit))
                .stream()
                .map(InternalViews::view)
                .toList();
        return ResponseEntity.ok(flights);
    }

    public record SubscribeRequest(
            @NotBlank @Pattern(regexp = "[a-z0-9-]{2,40}") String tenantId,
            @NotBlank @Pattern(regexp = "[a-z0-9-]{2,40}") String providerId,
            @NotBlank @Pattern(regexp = "[A-Z0-9]{2,8}\\d{1,5}") String operatingFlightNumber,
            @NotBlank @Pattern(regexp = "\\d{4}-\\d{2}-\\d{2}") String scheduledDate,
            @NotBlank @Pattern(regexp = "ARRIVAL|DEPARTURE") String direction) {
    }

    @PostMapping("/subscriptions")
    public ResponseEntity<Map<String, Object>> subscribe(@jakarta.validation.Valid @RequestBody SubscribeRequest request) {
        var result = coordinator.subscribe(request.tenantId(), request.providerId(),
                request.operatingFlightNumber(), request.scheduledDate(), request.direction());
        return ResponseEntity.ok(Map.of(
                "occurrenceId", result.occurrenceId().toString(),
                "trackingJobId", result.trackingJobId().toString(),
                "snapshot", result.snapshotJson()));
    }

    public record SearchRequest(
            @NotBlank @Pattern(regexp = "[a-z0-9-]{2,40}") String tenantId,
            @NotBlank @Pattern(regexp = "[a-z0-9-]{2,40}") String providerId,
            @NotBlank @Pattern(regexp = "[A-Za-z0-9]{2,8}[ ]?\\d{1,5}[A-Za-z]?") String operatingFlightNumber,
            @NotBlank @Pattern(regexp = "\\d{4}-\\d{2}-\\d{2}") String scheduledDate,
            @Pattern(regexp = "ARRIVAL|DEPARTURE") String direction) {
    }

    /**
     * Read-only lookup for the bot's flight card. The caller must still pass
     * the tenant/provider it is configured for; they are never taken from a
     * passenger-supplied field at the passenger-service boundary.
     */
    @PostMapping("/flights/search")
    public ResponseEntity<List<Map<String, Object>>> search(
            @jakarta.validation.Valid @RequestBody SearchRequest request) {
        return ResponseEntity.ok(searchService.search(request.tenantId(), request.providerId(),
                request.operatingFlightNumber(), request.scheduledDate(), request.direction()));
    }

    public record RouteSearchRequest(
            @NotBlank @Pattern(regexp = "[a-z0-9-]{2,40}") String tenantId,
            @NotBlank @Pattern(regexp = "[a-z0-9-]{2,40}") String providerId,
            @NotBlank @Pattern(regexp = "\\d{4}-\\d{2}-\\d{2}") String scheduledDate,
            @NotBlank @Pattern(regexp = "ARRIVAL|DEPARTURE") String direction,
            @NotBlank @Pattern(regexp = "[A-Z]{3}") String originIata,
            @NotBlank @Pattern(regexp = "[A-Z]{3}") String destinationIata,
            @Pattern(regexp = "MORNING|AFTERNOON|EVENING|NIGHT") String timeWindow,
            String cursor,
            @NotNull Integer limit) {
    }

    @PostMapping("/flights/route-search")
    public ResponseEntity<Map<String, Object>> routeSearch(
            @jakarta.validation.Valid @RequestBody RouteSearchRequest request) {
        var result = searchService.searchRoute(request.tenantId(), request.providerId(),
                request.scheduledDate(), request.direction(), request.originIata(),
                request.destinationIata(), request.timeWindow(), request.cursor(),
                request.limit() == null ? 5 : request.limit());
        return ResponseEntity.ok(Map.of(
                "items", result.items(),
                "nextCursor", result.nextCursor() == null ? "" : result.nextCursor(),
                "truncated", result.truncated()));
    }
}
