package com.cloudnova.airport.passenger.media;

import com.cloudnova.airport.passenger.config.AppProperties;
import com.cloudnova.airport.passenger.domain.MediaJobEntity;
import com.cloudnova.airport.passenger.domain.PassengerEntity;
import com.cloudnova.airport.passenger.domain.TelegramConversationEntity;
import com.cloudnova.airport.passenger.repo.MediaJobRepository;
import com.cloudnova.airport.passenger.service.FlightClient;
import com.cloudnova.airport.passenger.telegram.TelegramFlightCard;
import com.cloudnova.airport.passenger.telegram.TelegramGateway;
import com.cloudnova.airport.passenger.telegram.TelegramSessionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class MediaResultServiceTest {

    private final UUID passengerId = UUID.randomUUID();
    private final AppProperties properties = new AppProperties();
    private final TelegramSessionService sessions = mock(TelegramSessionService.class);
    private final FlightClient flightClient = mock(FlightClient.class);
    private final TelegramFlightCard cards = mock(TelegramFlightCard.class);
    private final TelegramGateway gateway = mock(TelegramGateway.class);
    private final MediaJobRepository jobs = mock(MediaJobRepository.class);
    private final MediaResultService service = new MediaResultService(sessions, flightClient,
            cards, gateway, new MediaTextExtractor(), jobs, properties);

    private TelegramConversationEntity conversation;
    private PassengerEntity passenger;
    private TelegramSessionService.Session session;
    private MediaJobEntity job;

    @BeforeEach
    void setUp() {
        properties.getTelegram().setTenantId("ams-demo");
        properties.getTelegram().setProviderId("mock-alpha");
        properties.getTelegram().setAirportIata("AMS");
        properties.getTelegram().setAirportName("Amsterdam Airport Schiphol");
        properties.getTelegram().setTimezone("Europe/Amsterdam");

        passenger = new PassengerEntity();
        passenger.setId(passengerId);
        conversation = new TelegramConversationEntity();
        conversation.setChatId("42");
        conversation.setPassengerId(passengerId);
        conversation.setLanguage("en");
        conversation.setVersion(1);
        conversation.setState("IDLE");
        session = new TelegramSessionService.Session(conversation, passenger);
        when(sessions.open("42")).thenReturn(session);
        when(sessions.save(any(TelegramSessionService.Session.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        doAnswer(invocation -> {
            String flightNumber = invocation.getArgument(1);
            LocalDate date = invocation.getArgument(2);
            String direction = invocation.getArgument(3);
            String state = invocation.getArgument(4);
            conversation.setPendingFlightNo(flightNumber);
            conversation.setPendingDate(date);
            conversation.setPendingDirection(direction);
            conversation.setState(state);
            return null;
        }).when(sessions).setPendingDetails(any(), any(), any(), any(), any());
        when(cards.render(any(), anyString())).thenReturn("CURRENT FLIGHT CARD");

        job = new MediaJobEntity();
        job.setId(UUID.randomUUID());
        job.setPassengerId(passengerId);
        job.setChatId("42");
        job.setConversationVersion(1);
        job.setStatus(MediaJobEntity.Status.PROCESSING);
        when(jobs.findById(job.getId())).thenReturn(Optional.of(job));
    }

    @Test
    void readyExtractionSearchesAndShowsTheExistingCardWithoutSubscribing() {
        when(flightClient.search("ams-demo", "mock-alpha", "KL1234",
                "2026-11-16", "DEPARTURE")).thenReturn(List.of(flight()));

        MediaResultService.Result result = service.handle(job,
                "BOARDING PASS FLIGHT KL1234 DATE 16 NOV 2026 DEPARTURE");

        assertThat(result).isEqualTo(MediaResultService.Result.COMPLETED);
        assertThat(conversation.getPendingFlightNo()).isEqualTo("KL1234");
        assertThat(conversation.getPendingDate()).isEqualTo(LocalDate.parse("2026-11-16"));
        assertThat(conversation.getPendingDirection()).isEqualTo("DEPARTURE");
        ArgumentCaptor<List<TelegramGateway.Button>> buttons = ArgumentCaptor.forClass(List.class);
        verify(gateway).sendMessage(eq("42"), eq("CURRENT FLIGHT CARD"), buttons.capture());
        assertThat(buttons.getValue().get(0).callbackData()).isEqualTo("cf:DEPARTURE");
    }

    @Test
    void missingDetailsAskForTheFlightNumber() {
        MediaResultService.Result result = service.handle(job, "BOARDING PASS DATE 16 NOV 2026");

        assertThat(result).isEqualTo(MediaResultService.Result.COMPLETED);
        verifyNoInteractions(flightClient);
        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(gateway).sendMessage(eq("42"), text.capture(), eq(List.of()));
        assertThat(text.getValue()).contains("could not determine the flight number");
    }

    @Test
    void ambiguousFlightNumberDoesNotSearch() {
        MediaResultService.Result result = service.handle(job,
                "FLIGHT KL1234 FLIGHT HV5685 16 NOV 2026");

        assertThat(result).isEqualTo(MediaResultService.Result.COMPLETED);
        verifyNoInteractions(flightClient);
    }

    @Test
    void anotherAirportIsExplainedWithoutSearching() {
        MediaResultService.Result result = service.handle(job,
                "AIRPORT: RTM FLIGHT KL1234 16 NOV 2026");

        assertThat(result).isEqualTo(MediaResultService.Result.COMPLETED);
        verifyNoInteractions(flightClient);
        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(gateway).sendMessage(eq("42"), text.capture(), eq(List.of()));
        assertThat(text.getValue()).contains("RTM").contains("AMS");
    }


    @Test
    void voiceFlightNumberWithoutDateIsPreservedForTheReply() {
        MediaResultService.Result result = service.handle(job, "FLIGHT KL1607");

        assertThat(result).isEqualTo(MediaResultService.Result.COMPLETED);
        assertThat(conversation.getPendingFlightNo()).isEqualTo("KL1607");
        assertThat(conversation.getPendingDate()).isNull();
        assertThat(conversation.getState()).isEqualTo("AWAIT_MEDIA_DETAILS");
        verifyNoInteractions(flightClient);
    }

    @Test
    void voiceDateWithoutFlightIsPreservedForTheReply() {
        MediaResultService.Result result = service.handle(job, "16 NOV 2026");

        assertThat(result).isEqualTo(MediaResultService.Result.COMPLETED);
        assertThat(conversation.getPendingDate()).isEqualTo(LocalDate.parse("2026-11-16"));
        assertThat(conversation.getPendingFlightNo()).isNull();
        assertThat(conversation.getState()).isEqualTo("AWAIT_MEDIA_DETAILS");
        verifyNoInteractions(flightClient);
    }    @Test
    void noTextAsksForTextInput() {
        MediaResultService.Result result = service.handle(job, " ");

        assertThat(result).isEqualTo(MediaResultService.Result.COMPLETED);
        verifyNoInteractions(flightClient);
        verify(gateway).sendMessage(eq("42"), anyString(), eq(List.of()));
    }

    @Test
    void lateResultAfterConversationChangeIsSuperseded() {
        conversation.setVersion(2);

        MediaResultService.Result result = service.handle(job,
                "FLIGHT KL1234 16 NOV 2026 DEPARTURE");

        assertThat(result).isEqualTo(MediaResultService.Result.SUPERSEDED);
        verifyNoInteractions(flightClient);
        verify(gateway, never()).sendMessage(anyString(), anyString(), any());
    }

    @Test
    void cancelledJobAfterSearchIsSuperseded() {
        when(flightClient.search(anyString(), anyString(), anyString(), anyString(), any()))
                .thenReturn(List.of(flight()));
        MediaJobEntity cancelled = new MediaJobEntity();
        cancelled.setId(job.getId());
        cancelled.setStatus(MediaJobEntity.Status.CANCELLED);
        when(jobs.findById(job.getId())).thenReturn(Optional.of(cancelled));

        MediaResultService.Result result = service.handle(job,
                "FLIGHT KL1234 16 NOV 2026 DEPARTURE");

        assertThat(result).isEqualTo(MediaResultService.Result.SUPERSEDED);
        verify(gateway, never()).sendMessage(anyString(), anyString(), any());
    }

    @Test
    void searchOutageIsRetryable() {
        when(flightClient.search(anyString(), anyString(), anyString(), anyString(), any()))
                .thenThrow(new IllegalStateException("flight service down"));

        assertThat(service.handle(job, "FLIGHT KL1234 16 NOV 2026 DEPARTURE"))
                .isEqualTo(MediaResultService.Result.RETRYABLE);
    }

    private Map<String, Object> flight() {
        Map<String, Object> flight = new LinkedHashMap<>();
        flight.put("operatingFlightNumber", "KL1234");
        flight.put("scheduledDate", "2026-11-16");
        flight.put("direction", "DEPARTURE");
        return flight;
    }
}
