package com.cloudnova.airport.passenger.media;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

class MediaTextExtractorTest {

    private final MediaTextExtractor extractor = new MediaTextExtractor();

    @Test
    void extractsFlightDateAndDirectionFromTicketText() {
        var result = extractor.extract("""
                BOARDING PASS
                FLIGHT KL1234
                DATE 16 NOV 2026
                FROM AMS TO BCN
                DEPARTURE
                """, "AMS");

        assertThat(result.status()).isEqualTo(MediaTextExtractor.Status.READY);
        assertThat(result.flightNumber()).isEqualTo("KL1234");
        assertThat(result.date()).isEqualTo(LocalDate.parse("2026-11-16"));
        assertThat(result.direction()).isEqualTo("DEPARTURE");
    }

    @Test
    void acceptsCompactIsoAndNumericDates() {
        assertThat(extractor.extract("FLIGHT KL1234 16NOV2026", "AMS").date())
                .isEqualTo(LocalDate.parse("2026-11-16"));
        assertThat(extractor.extract("FLIGHT HV5685 2026-11-20", "AMS").date())
                .isEqualTo(LocalDate.parse("2026-11-20"));
        assertThat(extractor.extract("FLIGHT U24098 16/11/2026", "AMS").date())
                .isEqualTo(LocalDate.parse("2026-11-16"));
    }

    @Test
    void acceptsOcrTextWhereTheKeywordRunsIntoTheFlightNumber() {
        var result = extractor.extract("BOARDING PASS FLIGHTKL1234 DATE 16 NOV 2026", "AMS");

        assertThat(result.status()).isEqualTo(MediaTextExtractor.Status.READY);
        assertThat(result.flightNumber()).isEqualTo("KL1234");
    }

    @Test
    void acceptsRealOcrSpacingFromTheMobileModel() {
        var result = extractor.extract("""
                BOARDING PASS
                FLIGHTKL1234
                DATE16NOV2026
                DEPARTURE
                """, "AMS");

        assertThat(result.status()).isEqualTo(MediaTextExtractor.Status.READY);
        assertThat(result.flightNumber()).isEqualTo("KL1234");
        assertThat(result.date()).isEqualTo(LocalDate.parse("2026-11-16"));
    }

    @Test
    void extractsDateEvenWhenTheFlightNumberIsMissing() {
        var result = extractor.extract("16 NOV 2026", "AMS");
        assertThat(result.status()).isEqualTo(MediaTextExtractor.Status.NEEDS_FLIGHT);
        assertThat(result.date()).isEqualTo(LocalDate.parse("2026-11-16"));
    }
    @Test
    void asksForMissingFlightNumber() {
        var result = extractor.extract("BOARDING PASS 16 NOV 2026 AMS BCN", "AMS");

        assertThat(result.status()).isEqualTo(MediaTextExtractor.Status.NEEDS_FLIGHT);
    }

    @Test
    void asksForMissingDate() {
        var result = extractor.extract("FLIGHT KL1234 DEPARTURE", "AMS");

        assertThat(result.status()).isEqualTo(MediaTextExtractor.Status.NEEDS_DATE);
        assertThat(result.flightNumber()).isEqualTo("KL1234");
    }

    @Test
    void refusesToChooseBetweenCompetingFlightNumbers() {
        var result = extractor.extract("FLIGHT KL1234 FLIGHT HV5685 16 NOV 2026", "AMS");

        assertThat(result.status()).isEqualTo(MediaTextExtractor.Status.AMBIGUOUS_FLIGHT);
        assertThat(result.flightCandidates()).isEqualTo(2);
    }

    @Test
    void refusesToChooseBetweenCompetingDates() {
        var result = extractor.extract("FLIGHT KL1234 16 NOV 2026 17 NOV 2026", "AMS");

        assertThat(result.status()).isEqualTo(MediaTextExtractor.Status.AMBIGUOUS_DATE);
    }

    @Test
    void reportsAnotherExplicitAirport() {
        var result = extractor.extract("AIRPORT: RTM FLIGHT KL1234 16 NOV 2026", "AMS");

        assertThat(result.status()).isEqualTo(MediaTextExtractor.Status.OTHER_AIRPORT);
        assertThat(result.otherAirport()).isEqualTo("RTM");
    }

    @Test
    void reportsNoText() {
        assertThat(extractor.extract("  ", "AMS").status())
                .isEqualTo(MediaTextExtractor.Status.NO_TEXT);
    }
}
