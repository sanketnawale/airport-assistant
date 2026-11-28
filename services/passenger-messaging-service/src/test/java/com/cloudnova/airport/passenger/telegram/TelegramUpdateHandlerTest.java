package com.cloudnova.airport.passenger.telegram;

import com.cloudnova.airport.passenger.config.AppProperties;
import com.cloudnova.airport.passenger.domain.FlightSubscriptionEntity;
import com.cloudnova.airport.passenger.domain.PassengerEntity;
import com.cloudnova.airport.passenger.domain.TelegramConversationEntity;
import com.cloudnova.airport.passenger.service.FlightClient;
import com.cloudnova.airport.passenger.service.SubscriptionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Journey logic against a fake Telegram gateway and mocked services. */
class TelegramUpdateHandlerTest {

    private FakeGateway gateway;
    private TelegramSessionService sessions;
    private FlightClient flightClient;
    private SubscriptionService subscriptions;
    private TelegramMediaHandler media;
    private TelegramUpdateHandler handler;

    private TelegramConversationEntity conversation;
    private PassengerEntity passenger;

    @BeforeEach
    void setUp() {
        AppProperties properties = new AppProperties();
        properties.getTelegram().setTenantId("ams-demo");
        properties.getTelegram().setProviderId("mock-alpha");
        properties.getTelegram().setAirportIata("AMS");
        properties.getTelegram().setAirportName("Amsterdam Airport Schiphol");
        properties.getTelegram().setTimezone("Europe/Amsterdam");

        gateway = new FakeGateway();
        sessions = mock(TelegramSessionService.class);
        flightClient = mock(FlightClient.class);
        subscriptions = mock(SubscriptionService.class);
        media = mock(TelegramMediaHandler.class);
        handler = new TelegramUpdateHandler(gateway, sessions, flightClient, subscriptions,
                new TelegramFlightCard(properties), media, properties);

        passenger = new PassengerEntity();
        passenger.setId(UUID.randomUUID());
        passenger.setTenantId("ams-demo");
        passenger.setLanguage("en");

        conversation = new TelegramConversationEntity();
        conversation.setChatId("42");
        conversation.setPassengerId(passenger.getId());
        conversation.setTenantId("ams-demo");
        conversation.setLanguage("en");
        conversation.setState("AWAIT_LANGUAGE");

        when(sessions.open("42")).thenReturn(new TelegramSessionService.Session(conversation, passenger));
        when(sessions.start(anyString(), anyString()))
                .thenReturn(new TelegramSessionService.Session(conversation, passenger));
        when(sessions.save(any(TelegramConversationEntity.class))).thenAnswer(i -> i.getArgument(0));
        when(sessions.save(any(TelegramSessionService.Session.class))).thenAnswer(i -> i.getArgument(0));
        doAnswer(invocation -> {
            TelegramSessionService.Session s = invocation.getArgument(0);
            TelegramConversationEntity c = s.conversation();
            c.setPendingFlightNo(null);
            c.setPendingDate(null);
            c.setPendingDirection(null);
            c.setPendingProvider(null);
            c.setPendingProviderFlightId(null);
            c.setPendingOccurrenceId(null);
            return null;
        }).when(sessions).clearPending(any(TelegramSessionService.Session.class));
        doAnswer(invocation -> {
            conversation.setPendingFlightNo(invocation.getArgument(1));
            conversation.setPendingDate(invocation.getArgument(2));
            conversation.setPendingDirection(invocation.getArgument(3));
            conversation.setState(invocation.getArgument(4));
            return null;
        }).when(sessions).setPendingDetails(any(), any(), any(), any(), any());
    }

    @Test
    void startOffersLanguages() {
        handler.handle(message(1, "/start"));

        assertEquals(1, gateway.texts.size());
        assertTrue(gateway.texts.get(0).text().contains("Choose your language"));
        assertEquals(2, gateway.texts.get(0).buttons().size());
        assertEquals("lang:en", gateway.texts.get(0).buttons().get(0).callbackData());
    }

    @Test
    void languageCallbackThenSearchShowsCardWithConfirm() {
        when(flightClient.search(eq("ams-demo"), eq("mock-alpha"), eq("KL1234"),
                eq("2026-11-16"), eq(null))).thenReturn(List.of(flight()));

        handler.handle(callback(2, "lang:nl"));
        conversation.setLanguage("nl");
        conversation.setState("AWAIT_FLIGHT");
        handler.handle(message(3, "KL1234 2026-11-16"));

        verify(sessions).setLanguage(any(), eq("nl"));
        assertEquals(2, gateway.texts.size());
        String card = gateway.texts.get(1).text();
        assertTrue(card.contains("KL1234"));
        assertTrue(card.contains("Amsterdam Airport Schiphol"));
        assertTrue(card.contains("Europe/Amsterdam"));
        assertTrue(card.contains("Bronactualiteit: actueel"));
        assertEquals("cf:DEPARTURE", gateway.texts.get(1).buttons().get(0).callbackData());
    }

    @Test
    void confirmSubscribesAndRendersSnapshot() {
        conversation.setPendingFlightNo("KL1234");
        conversation.setPendingDate(LocalDate.parse("2026-11-16"));
        conversation.setPendingProvider("mock-alpha");
        conversation.setState("AWAIT_FLIGHT");

        FlightSubscriptionEntity entity = new FlightSubscriptionEntity();
        entity.setId(UUID.randomUUID());
        when(subscriptions.subscribe(eq(passenger.getId()), eq("ams-demo"), eq("mock-alpha"),
                eq("KL1234"), eq("2026-11-16"), eq("DEPARTURE")))
                .thenReturn(new SubscriptionService.SubscribeOutcome(entity,
                        new FlightClient.SubscribeResponse("occ", "job", flight()), true));

        handler.handle(callback(4, "cf:DEPARTURE"));

        verify(subscriptions).subscribe(passenger.getId(), "ams-demo", "mock-alpha",
                "KL1234", "2026-11-16", "DEPARTURE");
        assertTrue(gateway.texts.get(0).text().contains("Subscribed"));
        assertTrue(gateway.texts.get(0).text().contains("KL1234"));
    }

    @Test
    void myFlightsOffersStopForEachSubscription() {
        FlightSubscriptionEntity entity = new FlightSubscriptionEntity();
        entity.setId(UUID.randomUUID());
        entity.setOperatingFlightNo("KL1234");
        entity.setScheduledDate(LocalDate.parse("2026-11-16"));
        entity.setDirection("DEPARTURE");
        when(subscriptions.list(passenger.getId())).thenReturn(List.of(entity));

        handler.handle(message(5, "/myflights"));

        assertEquals(2, gateway.texts.size());
        assertEquals("stop:" + entity.getId(), gateway.texts.get(1).buttons().get(0).callbackData());
    }

    @Test
    void stopCallbackCancelsOwnedSubscription() {
        UUID id = UUID.randomUUID();
        FlightSubscriptionEntity entity = new FlightSubscriptionEntity();
        entity.setId(id);
        entity.setOperatingFlightNo("KL1234");
        entity.setScheduledDate(LocalDate.parse("2026-11-16"));
        when(subscriptions.find(passenger.getId(), id)).thenReturn(Optional.of(entity));
        when(subscriptions.cancel(passenger.getId(), id)).thenReturn(true);

        handler.handle(callback(6, "stop:" + id));

        verify(subscriptions).cancel(passenger.getId(), id);
        assertTrue(gateway.texts.get(0).text().contains("Stopped"));
    }

    @Test
    void mediaMessageIsDelegatedWithoutStartingATextSearch() {
        conversation.setState("IDLE");
        TelegramUpdate.Message voice = new TelegramUpdate.Message(8, new TelegramUpdate.Chat(42),
                null, null, new TelegramUpdate.Voice("v1", "vu1", 5, "audio/ogg", 100L), null);

        handler.handle(new TelegramUpdate(8, voice, null));

        verify(media).handle(any(), eq(voice), eq(8L));
        verifyNoInteractions(flightClient);
    }
    @Test
    void dateOnlyReplyUsesPendingFlightFromVoice() {
        conversation.setState("AWAIT_MEDIA_DETAILS");
        conversation.setPendingFlightNo("KL1607");
        conversation.setPendingDirection("DEPARTURE");
        when(flightClient.search(eq("ams-demo"), eq("mock-alpha"), eq("KL1607"),
                eq("2026-11-22"), eq("DEPARTURE"))).thenReturn(List.of(flight()));

        handler.handle(message(20, "20261122"));

        verify(flightClient).search("ams-demo", "mock-alpha", "KL1607",
                "2026-11-22", "DEPARTURE");
        assertTrue(gateway.texts.get(gateway.texts.size() - 1).text().contains("KL1234"));
    }

    @Test
    void isoDateReplyUsesPendingFlightFromVoice() {
        conversation.setState("AWAIT_MEDIA_DETAILS");
        conversation.setPendingFlightNo("KL1607");
        when(flightClient.search(eq("ams-demo"), eq("mock-alpha"), eq("KL1607"),
                eq("2026-11-22"), eq(null))).thenReturn(List.of(flight()));

        handler.handle(message(21, "2026-11-22"));

        verify(flightClient).search("ams-demo", "mock-alpha", "KL1607",
                "2026-11-22", null);
    }

    @Test
    void flightOnlyReplyUsesPendingDateFromVoice() {
        conversation.setState("AWAIT_MEDIA_DETAILS");
        conversation.setPendingDate(LocalDate.parse("2026-11-16"));
        when(flightClient.search(eq("ams-demo"), eq("mock-alpha"), eq("KL1607"),
                eq("2026-11-16"), eq(null))).thenReturn(List.of(flight()));

        handler.handle(message(22, "KL1607"));

        verify(flightClient).search("ams-demo", "mock-alpha", "KL1607",
                "2026-11-16", null);
    }

    @Test
    void unrecognisedFlightInPendingDetailsAsksClearlyWithoutSearching() {
        conversation.setState("AWAIT_MEDIA_DETAILS");
        conversation.setPendingDate(LocalDate.parse("2026-11-16"));

        handler.handle(message(23, "not-a-flight"));

        verifyNoInteractions(flightClient);
        assertTrue(gateway.texts.get(gateway.texts.size() - 1).text()
                .contains("could not determine the flight number"));
    }

    @Test
    void cancelClearsPendingDetailsAndDateReplyDoesNotReuseThem() {
        conversation.setState("AWAIT_MEDIA_DETAILS");
        conversation.setPendingFlightNo("KL1607");
        handler.handle(callback(24, "cancel"));
        assertTrue(conversation.getPendingFlightNo() == null);

        handler.handle(message(25, "20261122"));

        verifyNoInteractions(flightClient);
    }

    @Test
    void completeNewSearchReplacesStalePendingDetails() {
        conversation.setState("AWAIT_MEDIA_DETAILS");
        conversation.setPendingFlightNo("KL1607");
        conversation.setPendingDate(LocalDate.parse("2026-11-16"));
        when(flightClient.search(eq("ams-demo"), eq("mock-alpha"), eq("HV1234"),
                eq("2026-12-01"), eq(null))).thenReturn(List.of(flight()));

        handler.handle(message(26, "HV1234 2026-12-01"));

        verify(flightClient).search("ams-demo", "mock-alpha", "HV1234",
                "2026-12-01", null);
    }
    private TelegramUpdate message(long id, String text) {
        return new TelegramUpdate(id,
                new TelegramUpdate.Message(id, new TelegramUpdate.Chat(42), text), null);
    }

    private TelegramUpdate callback(long id, String data) {
        return new TelegramUpdate(id, null,
                new TelegramUpdate.CallbackQuery("cb-" + id, new TelegramUpdate.Chat(42), data,
                        new TelegramUpdate.User(42, "Test")));
    }

    private Map<String, Object> flight() {
        Map<String, Object> offsets = new LinkedHashMap<>();
        offsets.put("scheduled", "2026-11-16T08:35:00Z");
        offsets.put("estimated", "2026-11-16T08:41:00Z");
        Map<String, Object> times = new LinkedHashMap<>();
        times.put("OFFBLOCK", offsets);
        Map<String, Object> flight = new LinkedHashMap<>();
        flight.put("operatingFlightNumber", "KL1234");
        flight.put("direction", "DEPARTURE");
        flight.put("scheduledDate", "2026-11-16");
        flight.put("originIata", "AMS");
        flight.put("destinationIata", "BCN");
        flight.put("status", "SCHEDULED");
        flight.put("sourceStatus", "SCH");
        flight.put("freshness", "CURRENT");
        flight.put("terminal", "1");
        flight.put("gate", "D12");
        flight.put("times", times);
        return flight;
    }

    private static final class FakeGateway implements TelegramGateway {
        private final List<Sent> texts = new ArrayList<>();

        @Override
        public boolean isConfigured() {
            return true;
        }

        @Override
        public List<TelegramUpdate> getUpdates(long offset, int timeoutSeconds, int limit) {
            return List.of();
        }

        @Override
        public void sendMessage(String chatId, String text, List<Button> buttons) {
            texts.add(new Sent(chatId, text, buttons));
        }

        @Override
        public void answerCallback(String callbackId, String text) {
        }

        private record Sent(String chatId, String text, List<Button> buttons) {
        }
    }
}
