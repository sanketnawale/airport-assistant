package com.cloudnova.airport.staff.service;

import com.cloudnova.airport.contracts.platform.InternalAuth;
import com.cloudnova.airport.staff.config.StaffProperties;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.util.List;
import java.util.Map;

@Component
public class StaffFlightClient {

    private final RestClient client;
    private final String internalToken;
    private final int limit;

    public StaffFlightClient(StaffProperties properties) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(2_000);
        requestFactory.setReadTimeout(3_000);
        this.client = RestClient.builder()
                .baseUrl(properties.getFlightServiceUrl())
                .requestFactory(requestFactory)
                .build();
        this.internalToken = properties.getInternalToken() == null
                ? "" : properties.getInternalToken();
        this.limit = Math.max(1, Math.min(50, properties.getDashboardFlightLimit()));
    }

    public FlightResult recentFlights(String tenantId) {
        try {
            List<Map<String, Object>> flights = client.get()
                    .uri(uri -> uri.path("/internal/flights")
                            .queryParam("tenantId", tenantId)
                            .queryParam("limit", limit)
                            .build())
                    .header(InternalAuth.HEADER, internalToken)
                    .retrieve()
                    .body(new ParameterizedTypeReference<List<Map<String, Object>>>() {
                    });
            return new FlightResult(flights == null ? List.of() : flights, false);
        } catch (RestClientException e) {
            return new FlightResult(List.of(), true);
        }
    }

    public record FlightResult(List<Map<String, Object>> flights, boolean unavailable) {
    }
}
