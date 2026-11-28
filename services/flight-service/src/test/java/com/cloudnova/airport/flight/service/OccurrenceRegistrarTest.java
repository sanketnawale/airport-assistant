package com.cloudnova.airport.flight.service;

import com.cloudnova.airport.contracts.flight.AirportFlightProvider;
import com.cloudnova.airport.contracts.flight.ProviderCapabilities;
import com.cloudnova.airport.flight.config.FlightProperties;
import com.cloudnova.airport.flight.domain.FlightOccurrenceEntity;
import com.cloudnova.airport.flight.domain.TrackingJobEntity;
import com.cloudnova.airport.flight.provider.ProviderRegistry;
import com.cloudnova.airport.flight.repo.FlightOccurrenceRepository;
import com.cloudnova.airport.flight.repo.TrackingJobRepository;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OccurrenceRegistrarTest {

    @Test
    void usesProviderMinimumPollIntervalWhenHigherThanGlobalSetting() {
        FlightProperties properties = new FlightProperties();
        properties.getTracking().setPollIntervalSeconds(10);

        AirportFlightProvider provider = mock(AirportFlightProvider.class);
        when(provider.capabilities()).thenReturn(new ProviderCapabilities(
                true, true, true, false, false, true, 60, Set.of()));
        ProviderRegistry providers = mock(ProviderRegistry.class);
        when(providers.get("schiphol")).thenReturn(Optional.of(provider));

        TrackingJobRepository jobs = mock(TrackingJobRepository.class);
        when(jobs.findByOccurrenceId(any())).thenReturn(Optional.empty());
        when(jobs.saveAndFlush(any(TrackingJobEntity.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        OccurrenceRegistrar registrar = new OccurrenceRegistrar(
                mock(FlightOccurrenceRepository.class), jobs, mock(CanonicalCodec.class),
                properties, providers);

        FlightOccurrenceEntity occurrence = new FlightOccurrenceEntity();
        occurrence.setId(UUID.randomUUID());
        occurrence.setProviderId("schiphol");

        TrackingJobEntity job = registrar.ensureJob(occurrence);

        assertThat(job.getPollIntervalSeconds()).isEqualTo(60);
    }
}
