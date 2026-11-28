package com.cloudnova.airport.passenger.telegram;

import com.cloudnova.airport.passenger.config.AppProperties;
import com.cloudnova.airport.passenger.domain.FlightSubscriptionEntity;
import com.cloudnova.airport.passenger.service.FlightClient;
import com.cloudnova.airport.passenger.service.SubscriptionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Conversation logic for the passenger journey. It depends only on the
 * channel gateway, flight lookup and subscription services: no Telegram URLs,
 * tokens or raw update payloads are handled here.
 */
@Component
public class TelegramUpdateHandler {

    private static final Logger LOG = LoggerFactory.getLogger(TelegramUpdateHandler.class);
    private static final String DATE = "(?:\\d{8}|\\d{4}-\\d{2}-\\d{2})";
    private static final Pattern SEARCH = Pattern.compile(
            "^([A-Za-z0-9]{2,3})\\s*(\\d{1,5}[A-Za-z]?)(?:\\s+(" + DATE + "))?$");
    private static final Pattern FLIGHT_ONLY = Pattern.compile(
            "^([A-Za-z0-9]{2,3})\\s*(\\d{1,5}[A-Za-z]?)$");
    private static final Pattern DATE_ONLY = Pattern.compile("^(" + DATE + ")$");
    private static final Pattern TRAILING_DIRECTION = Pattern.compile(
            "^(.*?)\\s+(ARRIVAL|DEPARTURE|A|D)$", Pattern.CASE_INSENSITIVE);

    private final TelegramGateway gateway;
    private final TelegramSessionService sessions;
    private final FlightClient flightClient;
    private final SubscriptionService subscriptions;
    private final TelegramFlightCard cards;
    private final TelegramMediaHandler media;
    private final FlightDiscoveryCoordinator discovery;
    private final AppProperties properties;

    public TelegramUpdateHandler(TelegramGateway gateway,
                                 TelegramSessionService sessions,
                                 FlightClient flightClient,
                                 SubscriptionService subscriptions,
                                 TelegramFlightCard cards,
                                 TelegramMediaHandler media,
                                 FlightDiscoveryCoordinator discovery,
                                 AppProperties properties) {
        this.gateway = gateway;
        this.sessions = sessions;
        this.flightClient = flightClient;
        this.subscriptions = subscriptions;
        this.cards = cards;
        this.media = media;
        this.discovery = discovery;
        this.properties = properties;
    }

    public void handle(TelegramUpdate update) {
        if (update.callback() != null) {
            handleCallback(update.callback());
        } else if (update.message() != null) {
            handleMessage(update.message(), update.updateId());
        }
    }

    private void handleMessage(TelegramUpdate.Message message, long updateId) {
        String chatId = message.chat().ref();
        String raw = message.text() == null ? "" : message.text().trim();
        String command = command(raw);

        if ("/start".equals(command)) {
            media.cancelPending(chatId);
            var session = sessions.start(chatId, "Telegram passenger");
            send(chatId, TelegramMessages.t(session.language(), "welcome"),
                    List.of(languageButton("en"), languageButton("nl")));
            return;
        }

        var session = sessions.open(chatId);
        String language = session.language();

        if (session.passenger() == null) {
            send(chatId, TelegramMessages.t(language, "not_started"), List.of());
            return;
        }
        if ("/help".equals(command)) {
            send(chatId, TelegramMessages.t(language, "help"), List.of());
            return;
        }
        if ("/myflights".equals(command)) {
            listSubscriptions(chatId, session.passenger().getId(), language, false);
            return;
        }
        if ("/stop".equals(command)) {
            media.cancelPending(chatId);
            sessions.clearPending(session);
            session.conversation().setState("AWAIT_FLIGHT");
            sessions.save(session);
            listSubscriptions(chatId, session.passenger().getId(), language, true);
            return;
        }
        if (message.hasMedia()) {
            if ("AWAIT_LANGUAGE".equals(session.conversation().getState())) {
                send(chatId, TelegramMessages.t(language, "choose_language"),
                        List.of(languageButton("en"), languageButton("nl")));
                return;
            }
            media.handle(session, message, updateId);
            return;
        }
        if (command != null) {
            send(chatId, TelegramMessages.t(language, "unknown"), List.of());
            return;
        }
        if (!raw.isBlank()) {
            media.cancelPending(chatId);
        }
        String state = session.conversation().getState();
        if (!"AWAIT_FLIGHT".equals(state) && !"AWAIT_MEDIA_DETAILS".equals(state)
                && !"AWAIT_DATE".equals(state) && !"AWAIT_PLACE".equals(state)
                && !"AWAIT_SELECTION".equals(state)) {
            send(chatId, TelegramMessages.t(language, "ask_flight"), List.of());
            return;
        }
        discovery.handleText(chatId, session, raw);
    }

    private void handleCallback(TelegramUpdate.CallbackQuery callback) {
        String data = callback.data() == null ? "" : callback.data();
        String chatId = callback.chat() == null ? null : callback.chat().ref();
        if (chatId == null) {
            safeAnswer(callback.id(), null);
            return;
        }
        safeAnswer(callback.id(), null);

        var session = sessions.open(chatId);
        if (data.startsWith("lang:")) {
            String language = TelegramMessages.normalise(data.substring("lang:".length()));
            if (session.passenger() == null) {
                session = sessions.start(chatId, "Telegram passenger");
            }
            sessions.setLanguage(session, language);
            send(chatId, TelegramMessages.t(language, "ask_flight"), List.of());
            return;
        }
        if (session.passenger() == null) {
            send(chatId, TelegramMessages.t(session.language(), "not_started"), List.of());
            return;
        }
        if ("cancel".equals(data)) {
            media.cancelPending(chatId);
            sessions.clearPending(session);
            session.conversation().setState("AWAIT_FLIGHT");
            sessions.save(session);
            send(chatId, TelegramMessages.t(session.language(), "cancelled"), List.of());
            return;
        }
        if (data.startsWith("cf:")) {
            media.cancelPending(chatId);
            confirm(chatId, session, data.substring("cf:".length()));
            return;
        }
        if (data.startsWith("stop:")) {
            media.cancelPending(chatId);
            stop(chatId, session, data.substring("stop:".length()));
            return;
        }
        if (data.startsWith("date:")) {
            discovery.handleDateChoice(chatId, session, data.substring("date:".length()));
            return;
        }
        if (data.startsWith("place:")) {
            discovery.handlePlaceChoice(chatId, session, data.substring("place:".length()));
            return;
        }
        if (data.startsWith("sel:")) {
            discovery.handleSelection(chatId, session, data.substring("sel:".length()));
            return;
        }
        if (data.startsWith("more:")) {
            discovery.handleMore(chatId, session, data.substring("more:".length()));
            return;
        }
        send(chatId, TelegramMessages.t(session.language(), "expired"), List.of());
    }

    private void handleSearch(String chatId, TelegramSessionService.Session session, String raw) {
        String language = session.language();
        ParsedSearch input = parseSearch(raw);
        var conversation = session.conversation();
        boolean awaitingDetails = "AWAIT_MEDIA_DETAILS".equals(conversation.getState());
        LOG.debug("Search state={} stateVersion={} pendingFlight={} pendingDate={} "
                        + "inputFlight={} inputDate={} inputDirection={}",
                conversation.getState(), conversation.getVersion(),
                conversation.getPendingFlightNo() != null, conversation.getPendingDate() != null,
                input.flightNumber() != null, input.date() != null, input.direction() != null);

        if (input.flightNumber() != null && input.date() != null) {
            sessions.clearPending(session);
            search(chatId, session, input.flightNumber(), input.date(), input.direction());
            return;
        }
        if (input.date() != null) {
            if (conversation.getPendingFlightNo() != null) {
                search(chatId, session, conversation.getPendingFlightNo(), input.date(),
                        firstNonNull(input.direction(), conversation.getPendingDirection()));
            } else if (awaitingDetails) {
                sessions.setPendingDetails(session, null, input.date(), input.direction(),
                        "AWAIT_MEDIA_DETAILS");
                send(chatId, TelegramMessages.t(language, "media_need_flight"), List.of());
            } else {
                send(chatId, TelegramMessages.t(language, "bad_search"), List.of());
            }
            return;
        }
        if (input.flightNumber() != null) {
            if (awaitingDetails && conversation.getPendingDate() != null) {
                search(chatId, session, input.flightNumber(), conversation.getPendingDate(),
                        firstNonNull(input.direction(), conversation.getPendingDirection()));
            } else if (awaitingDetails) {
                sessions.setPendingDetails(session, input.flightNumber(), null, input.direction(),
                        "AWAIT_MEDIA_DETAILS");
                send(chatId, TelegramMessages.t(language, "media_need_date",
                        input.flightNumber()), List.of());
            } else {
                LocalDate today = LocalDate.now(ZoneId.of(properties.getTelegram().getTimezone()));
                sessions.clearPending(session);
                search(chatId, session, input.flightNumber(), today, input.direction());
            }
            return;
        }
        if (awaitingDetails && conversation.getPendingFlightNo() != null
                && conversation.getPendingDate() == null) {
            send(chatId, TelegramMessages.t(language, "media_need_date",
                    conversation.getPendingFlightNo()), List.of());
        } else if (awaitingDetails && conversation.getPendingDate() != null
                && conversation.getPendingFlightNo() == null) {
            send(chatId, TelegramMessages.t(language, "media_need_flight"), List.of());
        } else {
            send(chatId, TelegramMessages.t(language, "bad_search"), List.of());
        }
    }

    private void search(String chatId, TelegramSessionService.Session session,
                        String flightNumber, LocalDate date, String direction) {
        String language = session.language();
        List<Map<String, Object>> flights;
        try {
            flights = flightClient.search(properties.getTelegram().getTenantId(),
                    properties.getTelegram().getProviderId(), flightNumber, date.toString(), direction);
        } catch (RuntimeException e) {
            LOG.warn("Flight search failed ({})", e.getClass().getSimpleName());
            send(chatId, TelegramMessages.t(language, "search_error"), List.of());
            return;
        }
        if (flights.isEmpty()) {
            send(chatId, TelegramMessages.t(language, "not_found", flightNumber, date), List.of());
            return;
        }


        sessions.setPendingDetails(session, flightNumber, date, direction, "AWAIT_FLIGHT");

        if (flights.size() > 1) {
            send(chatId, TelegramMessages.t(language, "multiple", flights.size()), List.of());
        }
        for (Map<String, Object> flight : flights) {
            String flightDirection = String.valueOf(flight.get("direction"));
            send(chatId, cards.render(flight, language), List.of(
                    new TelegramGateway.Button(TelegramMessages.t(language, "confirm"),
                            "cf:" + flightDirection),
                    new TelegramGateway.Button(TelegramMessages.t(language, "cancel"), "cancel")));
        }
    }

    private ParsedSearch parseSearch(String raw) {
        String text = raw == null ? "" : raw.trim();
        String direction = null;
        Matcher directionMatcher = TRAILING_DIRECTION.matcher(text);
        if (directionMatcher.matches()) {
            direction = normaliseDirection(directionMatcher.group(2));
            text = directionMatcher.group(1).trim();
        }

        LocalDate date = parseDate(text);
        if (date != null) {
            return new ParsedSearch(null, date, direction);
        }
        Matcher matcher = SEARCH.matcher(text);
        if (matcher.matches()) {
            String flightNumber = (matcher.group(1) + matcher.group(2)).toUpperCase(Locale.ROOT);
            LocalDate parsedDate = matcher.group(3) == null ? null : parseDate(matcher.group(3));
            return new ParsedSearch(flightNumber, parsedDate, direction);
        }
        Matcher flightOnly = FLIGHT_ONLY.matcher(text);
        if (flightOnly.matches()) {
            return new ParsedSearch((flightOnly.group(1) + flightOnly.group(2))
                    .toUpperCase(Locale.ROOT), null, direction);
        }
        return new ParsedSearch(null, null, direction);
    }

    private LocalDate parseDate(String value) {
        if (value == null || !DATE_ONLY.matcher(value).matches()) {
            return null;
        }
        try {
            return value.length() == 8
                    ? LocalDate.parse(value, DateTimeFormatter.BASIC_ISO_DATE)
                    : LocalDate.parse(value, DateTimeFormatter.ISO_LOCAL_DATE);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String normaliseDirection(String value) {
        String upper = value.toUpperCase(Locale.ROOT);
        return "A".equals(upper) ? "ARRIVAL" : "D".equals(upper) ? "DEPARTURE" : upper;
    }

    private static String firstNonNull(String first, String second) {
        return first != null ? first : second;
    }

    private record ParsedSearch(String flightNumber, LocalDate date, String direction) {
    }
    private void confirm(String chatId, TelegramSessionService.Session session, String direction) {
        String language = session.language();
        var pending = session.conversation();
        if (pending.getPendingFlightNo() == null || pending.getPendingDate() == null
                || !("ARRIVAL".equals(direction) || "DEPARTURE".equals(direction))) {
            send(chatId, TelegramMessages.t(language, "expired"), List.of());
            return;
        }
        SubscriptionService.SubscribeOutcome outcome;
        try {
            outcome = subscriptions.subscribe(session.passenger().getId(),
                    properties.getTelegram().getTenantId(),
                    properties.getTelegram().getProviderId(), pending.getPendingFlightNo(),
                    pending.getPendingDate().toString(), direction);
        } catch (org.springframework.web.client.HttpClientErrorException.NotFound e) {
            send(chatId, TelegramMessages.t(language, "not_found",
                    pending.getPendingFlightNo(), pending.getPendingDate()), List.of());
            return;
        } catch (RuntimeException e) {
            LOG.warn("Telegram subscribe failed ({})", e.getClass().getSimpleName());
            send(chatId, TelegramMessages.t(language, "subscribe_error"), List.of());
            return;
        }

        sessions.clearPending(session);
        session.conversation().setState("IDLE");
        sessions.save(session);

        String key = outcome.created() ? "subscribed" : "already";
        send(chatId, cards.render(outcome.snapshot().snapshot(), language)
                + "\n\n" + TelegramMessages.t(language, key), List.of());
    }

    private void listSubscriptions(String chatId, UUID passengerId, String language, boolean stopMode) {
        List<FlightSubscriptionEntity> active = subscriptions.list(passengerId);
        if (active.isEmpty()) {
            send(chatId, TelegramMessages.t(language, "myflights_empty"), List.of());
            return;
        }
        send(chatId, TelegramMessages.t(language, stopMode ? "stop_title" : "myflights_title"),
                List.of());
        for (FlightSubscriptionEntity subscription : active) {
            String text = subscription.getOperatingFlightNo() + " "
                    + TelegramMessages.t(language, "DEPARTURE".equals(subscription.getDirection())
                    ? "direction_departure" : "direction_arrival")
                    + " - " + subscription.getScheduledDate()
                    + " (" + properties.getTelegram().getTimezone() + ")";
            send(chatId, text, List.of(new TelegramGateway.Button(
                    TelegramMessages.t(language, "stop"), "stop:" + subscription.getId())));
        }
    }

    private void stop(String chatId, TelegramSessionService.Session session, String subscriptionId) {
        String language = session.language();
        UUID id;
        try {
            id = UUID.fromString(subscriptionId);
        } catch (RuntimeException e) {
            send(chatId, TelegramMessages.t(language, "stop_missing"), List.of());
            return;
        }
        Optional<FlightSubscriptionEntity> found = subscriptions.find(session.passenger().getId(), id);
        if (found.isEmpty() || !subscriptions.cancel(session.passenger().getId(), id)) {
            send(chatId, TelegramMessages.t(language, "stop_missing"), List.of());
            return;
        }
        send(chatId, TelegramMessages.t(language, "stopped",
                found.get().getOperatingFlightNo(), found.get().getScheduledDate()), List.of());
    }

    private TelegramGateway.Button languageButton(String language) {
        return new TelegramGateway.Button(TelegramMessages.t(language, "language_" + language),
                "lang:" + language);
    }

    private void safeAnswer(String callbackId, String text) {
        if (callbackId == null) {
            return;
        }
        try {
            gateway.answerCallback(callbackId, text);
        } catch (RuntimeException ignored) {
            // Answering is best-effort; the update itself must still be handled.
        }
    }

    private void send(String chatId, String text, List<TelegramGateway.Button> buttons) {
        gateway.sendMessage(chatId, text, buttons);
    }

    private static String command(String raw) {
        if (!raw.startsWith("/")) {
            return null;
        }
        String first = raw.split("\\s+", 2)[0];
        int at = first.indexOf('@');
        return (at > 0 ? first.substring(0, at) : first).toLowerCase(Locale.ROOT);
    }
}
