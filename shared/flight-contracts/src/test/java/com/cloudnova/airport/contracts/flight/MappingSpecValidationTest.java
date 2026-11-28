package com.cloudnova.airport.contracts.flight;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MappingSpecValidationTest {

    private MappingSpec.Builder valid() {
        return MappingSpec.builder("test-provider", "test-tenant", "AMS",
                        "https://provider.example.com", "Europe/Amsterdam")
                .trustedHosts("provider.example.com");
    }

    @Test
    void validSpecBuilds() {
        MappingSpec spec = valid().build();
        assertEquals("test-provider", spec.providerId());
        assertEquals("test-tenant", spec.tenantId());
    }

    @Test
    void rejectsUntrustedBaseUrlHost() {
        assertThrows(IllegalArgumentException.class, () ->
                MappingSpec.builder("p", "t", "AMS", "https://evil.example.com",
                        "Europe/Amsterdam").trustedHosts("other.example.com").build());
    }

    @Test
    void rejectsMissingTrustedHosts() {
        assertThrows(IllegalArgumentException.class, () ->
                MappingSpec.builder("p", "t", "AMS", "https://provider.example.com",
                        "Europe/Amsterdam").build());
    }

    @Test
    void rejectsInvalidTimezone() {
        assertThrows(Exception.class, () ->
                MappingSpec.builder("p", "t", "AMS", "https://provider.example.com",
                        "Not/AZone").trustedHosts("provider.example.com").build());
    }

    @Test
    void rejectsBadAirportCode() {
        assertThrows(IllegalArgumentException.class, () ->
                MappingSpec.builder("p", "t", "AMSTERDAM", "https://provider.example.com",
                        "Europe/Amsterdam").trustedHosts("provider.example.com").build());
    }

    @Test
    void rejectsSameDirectionTokens() {
        assertThrows(IllegalArgumentException.class, () ->
                valid().directionTokens("DEP", "DEP").build());
    }

    @Test
    void statusLookupIsCaseInsensitiveAndTrimmed() {
        MappingSpec spec = valid().status("sch", FlightStatus.SCHEDULED).build();
        assertTrue(spec.mapStatus(" SCH ") == FlightStatus.SCHEDULED);
        assertNull(spec.mapStatus("NOPE"));
    }
}
