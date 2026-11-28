package com.cloudnova.airport.staff.service;

import com.cloudnova.airport.staff.config.StaffProperties;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class StaffFlightClientTest {

    @Test
    void sendsTheInternalTokenAndClampsTheLimit() throws Exception {
        AtomicReference<String> query = new AtomicReference<>();
        AtomicReference<String> token = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/internal/flights", exchange -> {
            query.set(exchange.getRequestURI().getRawQuery());
            token.set(exchange.getRequestHeaders().getFirst("X-Internal-Token"));
            byte[] body = """
                    [{"operatingFlightNumber":"KL1234","direction":"DEPARTURE",
                      "scheduledDate":"2026-11-20","status":"SCHEDULED",
                      "freshness":"CURRENT","gate":"D12"}]
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            StaffProperties properties = new StaffProperties();
            properties.setFlightServiceUrl("http://localhost:" + server.getAddress().getPort());
            properties.setInternalToken("staff-test-token");
            properties.setDashboardFlightLimit(500);

            StaffFlightClient client = new StaffFlightClient(properties);
            StaffFlightClient.FlightResult result = client.recentFlights("ams-demo");

            assertThat(result.unavailable()).isFalse();
            assertThat(result.flights()).hasSize(1);
            assertThat(result.flights().get(0).get("operatingFlightNumber")).isEqualTo("KL1234");
            assertThat(query.get()).contains("tenantId=ams-demo").contains("limit=50");
            assertThat(token.get()).isEqualTo("staff-test-token");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void reportsAnUnavailableSourceWithoutThrowing() {
        StaffProperties properties = new StaffProperties();
        properties.setFlightServiceUrl("http://localhost:1");
        properties.setInternalToken("staff-test-token");

        StaffFlightClient client = new StaffFlightClient(properties);
        StaffFlightClient.FlightResult result = client.recentFlights("ams-demo");

        assertThat(result.unavailable()).isTrue();
        assertThat(result.flights()).isEmpty();
    }
}
