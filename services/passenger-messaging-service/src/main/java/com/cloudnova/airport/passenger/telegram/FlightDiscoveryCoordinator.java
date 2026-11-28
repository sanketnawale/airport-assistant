package com.cloudnova.airport.passenger.telegram;

import com.cloudnova.airport.passenger.config.AppProperties;
import com.cloudnova.airport.passenger.domain.TelegramConversationEntity;
import com.cloudnova.airport.passenger.repo.SearchSelectionStore;
import com.cloudnova.airport.passenger.service.AirportCatalogue;
import com.cloudnova.airport.passenger.service.FlightClient;
import com.cloudnova.airport.passenger.service.FlightDiscoveryParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Shared discovery for text, transcription and OCR: parse, merge pending
 * details, ask only for missing information, list a small paginated selection
 * with opaque expiring tokens, and never subscribe until Confirm.
 */
@Service
public class FlightDiscoveryCoordinator {

    private static final Logger LOG = LoggerFactory.getLogger(FlightDiscoveryCoordinator.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern DATE_ONLY = Pattern.compile("^\\d{8}$|^\\d{4}-\\d{2}-\\d{2}$");
    private static final Pattern CODE_ONLY = Pattern.compile("^[A-Za-z]{3}$");
    private static final int PAGE_SIZE = 3;
    private static final Duration TOKEN_TTL = Duration.ofMinutes(10);

    private final TelegramSessionService sessions;
    private final FlightClient flightClient;
    private final TelegramFlightCard cards;
    private final TelegramGateway gateway;
    private final FlightDiscoveryParser parser;
    private final AirportCatalogue catalogue;
    private final SearchSelectionStore selections;
    private final AppProperties properties;
    private final Clock clock;

    @Autowired
    public FlightDiscoveryCoordinator(TelegramSessionService sessions,
                                      FlightClient flightClient,
                                      TelegramFlightCard cards,
                                      TelegramGateway gateway,
                                      FlightDiscoveryParser parser,
                                      AirportCatalogue catalogue,
                                      SearchSelectionStore selections,
                                      AppProperties properties) {
        this(sessions, flightClient, cards, gateway, parser, catalogue, selections, properties,
                Clock.systemDefaultZone());
    }

    FlightDiscoveryCoordinator(TelegramSessionService sessions,
                                FlightClient flightClient,
                                TelegramFlightCard cards,
                                TelegramGateway gateway,
                                FlightDiscoveryParser parser,
                                AirportCatalogue catalogue,
                                SearchSelectionStore selections,
                                AppProperties properties,
                                Clock clock) {
        this.sessions = sessions;
        this.flightClient = flightClient;
        this.cards = cards;
        this.gateway = gateway;
        this.parser = parser;
        this.catalogue = catalogue;
        this.selections = selections;
        this.properties = properties;
        this.clock = clock;
    }

    public void handleText(String chatId, TelegramSessionService.Session session, String raw) {
        String language = session.language();
        var conversation = session.conversation();
        String trimmed = raw == null ? "" : raw.trim();
        LocalDate dateOnly = parseDateOnly(trimmed);
        if (dateOnly != null && (hasPendingFlight(conversation) || hasPendingRoute(conversation))) {
            sessions.setPendingSearch(session, conversation.getPendingFlightNo(), dateOnly,
                    conversation.getPendingOriginIata(), conversation.getPendingDestinationIata(),
                    conversation.getPendingDirection(), conversation.getPendingTimeWindow(), null,
                    "AWAIT_FLIGHT");
            executePending(chatId, session);
            return;
        }
        if ("AWAIT_PLACE".equals(conversation.getState())) {
            AirportCatalogue.Place place = resolvePlaceInput(trimmed);
            if (place != null && place.codes().size() == 1) {
                applyPlace(chatId, session, place.codes().get(0));
                return;
            }
        }
        String flightOnly = parseFlightOnly(trimmed);
        if (flightOnly != null && conversation.getPendingDate() != null) {
            sessions.setPendingSearch(session, flightOnly, conversation.getPendingDate(),
                    conversation.getPendingOriginIata(), conversation.getPendingDestinationIata(),
                    conversation.getPendingDirection(), conversation.getPendingTimeWindow(), null,
                    "AWAIT_FLIGHT");
            executePending(chatId, session);
            return;
        }

        sessions.clearPending(session);
        FlightDiscoveryParser.Discovery discovery = parser.parse(trimmed,
                properties.getTelegram().getAirportIata(), clock);
        if (LOG.isDebugEnabled()) {
            LOG.debug("Discovery status={} flight={} origin={} destination={} date={} window={}",
                    discovery.status(), discovery.flightNumber(), discovery.originIata(),
                    discovery.destinationIata(), discovery.date() != null, discovery.timeWindow());
        }
        apply(chatId, session, discovery);
    }

    public void handleMedia(String chatId, TelegramSessionService.Session session, String text) {
        FlightDiscoveryParser.Discovery discovery = parser.parse(text,
                properties.getTelegram().getAirportIata(), clock);
        apply(chatId, session, discovery);
    }

    public void handleDateChoice(String chatId, TelegramSessionService.Session session, String choice) {
        var conversation = session.conversation();
        if ("choose".equals(choice)) {
            sessions.setPendingSearch(session, conversation.getPendingFlightNo(),
                    conversation.getPendingDate(), conversation.getPendingOriginIata(),
                    conversation.getPendingDestinationIata(), conversation.getPendingDirection(),
                    conversation.getPendingTimeWindow(), conversation.getPendingPlaceRole(),
                    "AWAIT_DATE");
            send(chatId, session.language(), "date_choose");
            return;
        }
        LocalDate today = LocalDate.now(clock.withZone(airportZone()));
        LocalDate date = "tomorrow".equals(choice) ? today.plusDays(1) : today;
        sessions.setPendingSearch(session, conversation.getPendingFlightNo(), date,
                conversation.getPendingOriginIata(), conversation.getPendingDestinationIata(),
                conversation.getPendingDirection(), conversation.getPendingTimeWindow(),
                conversation.getPendingPlaceRole(), "AWAIT_FLIGHT");
        executePending(chatId, session);
    }

    public void handleSelection(String chatId, TelegramSessionService.Session session, String tokenValue) {
        var conversation = session.conversation();
        UUID token;
        try {
            token = UUID.fromString(tokenValue);
        } catch (RuntimeException e) {
            send(chatId, session.language(), "selection_expired");
            return;
        }
        var found = selections.find(token, session.passenger().getId(), chatId);
        if (found.isEmpty() || !"OPTION".equals(found.get().kind())
                || conversation.getVersion() != found.get().version()) {
            send(chatId, session.language(), "selection_expired");
            return;
        }
        Map<String, Object> flight = parseMap(found.get().payloadJson());
        String direction = textValue(flight.get("direction"));
        String flightNumber = textValue(flight.get("operatingFlightNumber"));
        String date = textValue(flight.get("scheduledDate"));
        sessions.setPendingDetails(session, flightNumber, LocalDate.parse(date), direction,
                "AWAIT_FLIGHT");
        gateway.sendMessage(chatId, cards.render(flight, session.language()), List.of(
                new TelegramGateway.Button(TelegramMessages.t(session.language(), "confirm"),
                        "cf:" + direction),
                new TelegramGateway.Button(TelegramMessages.t(session.language(), "cancel"), "cancel")));
    }

    public void handleMore(String chatId, TelegramSessionService.Session session, String tokenValue) {
        var conversation = session.conversation();
        UUID token;
        try {
            token = UUID.fromString(tokenValue);
        } catch (RuntimeException e) {
            send(chatId, session.language(), "selection_expired");
            return;
        }
        var found = selections.find(token, session.passenger().getId(), chatId);
        if (found.isEmpty() || !"PAGE".equals(found.get().kind())
                || conversation.getVersion() != found.get().version()) {
            send(chatId, session.language(), "selection_expired");
            return;
        }
        Map<String, Object> query = parseMap(found.get().payloadJson());
        String origin = textValue(query.get("origin"));
        String destination = textValue(query.get("destination"));
        String direction = textValue(query.get("direction"));
        String date = textValue(query.get("date"));
        String cursor = textValue(query.get("cursor"));
        String timeWindow = textValue(query.get("timeWindow"));
        presentRoutePage(chatId, session, origin, destination, direction, LocalDate.parse(date),
                timeWindow, cursor);
    }

    private void apply(String chatId, TelegramSessionService.Session session,
                       FlightDiscoveryParser.Discovery discovery) {
        String language = session.language();
        switch (discovery.status()) {
            case NO_TEXT -> send(chatId, language, "media_no_text");
            case OUT_OF_SCOPE -> {
                sessions.setPendingDetails(session, null, null, null, "AWAIT_FLIGHT");
                send(chatId, language, "route_out_of_scope",
                        properties.getTelegram().getAirportName(),
                        properties.getTelegram().getAirportIata(),
                        discovery.outOfScopeRoute());
            }
            case CONFLICTING -> send(chatId, language, "search_conflict");
            case AMBIGUOUS_DATE -> send(chatId, language, "ambiguous_date");
            case AMBIGUOUS_PLACE -> {
                sessions.setPendingSearch(session, discovery.flightNumber(), discovery.date(),
                        discovery.originIata(), discovery.destinationIata(), discovery.direction(),
                        discovery.timeWindow(), discovery.placeRole(), "AWAIT_PLACE");
                sendPlaceClarification(chatId, session, discovery);
            }
            case NEEDS_FLIGHT -> {
                sessions.setPendingSearch(session, null, discovery.date(), discovery.originIata(),
                        discovery.destinationIata(), discovery.direction(), discovery.timeWindow(),
                        discovery.placeRole(), "AWAIT_MEDIA_DETAILS");
                send(chatId, language, "media_need_flight");
            }
            case NEEDS_DATE -> {
                sessions.setPendingSearch(session, discovery.flightNumber(), null,
                        discovery.originIata(), discovery.destinationIata(), discovery.direction(),
                        discovery.timeWindow(), discovery.placeRole(), "AWAIT_DATE");
                gateway.sendMessage(chatId, TelegramMessages.t(language, "choose_date"), List.of(
                        new TelegramGateway.Button(TelegramMessages.t(language, "today"), "date:today"),
                        new TelegramGateway.Button(TelegramMessages.t(language, "tomorrow"), "date:tomorrow"),
                        new TelegramGateway.Button(TelegramMessages.t(language, "date_choose_label"), "date:choose")));
            }
            case READY -> {
                if (discovery.flightNumber() != null) {
                    sessions.setPendingDetails(session, discovery.flightNumber(), discovery.date(),
                            discovery.direction(), "AWAIT_FLIGHT");
                    searchNumber(chatId, session, discovery);
                } else {
                    presentRoutePage(chatId, session, discovery.originIata(),
                            discovery.destinationIata(), discovery.direction(), discovery.date(),
                            discovery.timeWindow(), null);
                }
            }
        }
    }

    private void executePending(String chatId, TelegramSessionService.Session session) {
        var conversation = session.conversation();
        if (conversation.getPendingFlightNo() != null) {
            sessions.setPendingDetails(session, conversation.getPendingFlightNo(),
                    conversation.getPendingDate(), conversation.getPendingDirection(), "AWAIT_FLIGHT");
            List<Map<String, Object>> flights = numberSearch(chatId, session,
                    conversation.getPendingFlightNo(), conversation.getPendingDate(),
                    conversation.getPendingDirection());
            presentNumberResults(chatId, session, flights);
        } else if (hasPendingRoute(conversation)) {
            presentRoutePage(chatId, session, conversation.getPendingOriginIata(),
                    conversation.getPendingDestinationIata(), conversation.getPendingDirection(),
                    conversation.getPendingDate(), conversation.getPendingTimeWindow(), null);
        } else {
            send(chatId, session.language(), "media_need_flight");
        }
    }

    private void searchNumber(String chatId, TelegramSessionService.Session session,
                              FlightDiscoveryParser.Discovery discovery) {
        List<Map<String, Object>> flights = numberSearch(chatId, session, discovery.flightNumber(),
                discovery.date(), discovery.direction());
        if (flights != null) {
            presentNumberResults(chatId, session, flights);
        }
    }

    private List<Map<String, Object>> numberSearch(String chatId, TelegramSessionService.Session session,
                                                    String flightNumber, LocalDate date, String direction) {
        try {
            return flightClient.search(properties.getTelegram().getTenantId(),
                    properties.getTelegram().getProviderId(), flightNumber, date.toString(), direction);
        } catch (RuntimeException e) {
            LOG.warn("Flight number search failed ({})", e.getClass().getSimpleName());
            send(chatId, session.language(), "search_error");
            return List.of();
        }
    }

    private void presentNumberResults(String chatId, TelegramSessionService.Session session,
                                      List<Map<String, Object>> flights) {
        if (flights.isEmpty()) {
            return;
        }
        if (flights.size() > 1) {
            send(chatId, session.language(), "multiple", flights.size());
        }
        for (Map<String, Object> flight : flights) {
            String direction = textValue(flight.get("direction"));
            gateway.sendMessage(chatId, cards.render(flight, session.language()), List.of(
                    new TelegramGateway.Button(TelegramMessages.t(session.language(), "confirm"),
                            "cf:" + direction),
                    new TelegramGateway.Button(TelegramMessages.t(session.language(), "cancel"), "cancel")));
        }
    }

    private void presentRoutePage(String chatId, TelegramSessionService.Session session,
                                  String origin, String destination, String direction, LocalDate date,
                                  String timeWindow, String cursor) {
        FlightClient.RouteSearchResponse result;
        try {
            result = flightClient.routeSearch(properties.getTelegram().getTenantId(),
                    properties.getTelegram().getProviderId(), date.toString(), direction, origin,
                    destination, timeWindow, cursor, PAGE_SIZE);
        } catch (RuntimeException e) {
            LOG.warn("Route search failed ({})", e.getClass().getSimpleName());
            send(chatId, session.language(), "search_error");
            return;
        }
        if (result.items().isEmpty()) {
            send(chatId, session.language(), "route_not_found", origin, destination, date);
            return;
        }
        sessions.setPendingSearch(session, null, date, origin, destination, direction, timeWindow,
                null, "AWAIT_SELECTION");
        long version = session.conversation().getVersion();
        List<TelegramGateway.Button> buttons = new ArrayList<>();
        StringBuilder lines = new StringBuilder();
        for (Map<String, Object> flight : result.items()) {
            UUID token = selections.create(chatId, session.passenger().getId(), version, "OPTION",
                    JSON.writeValueAsString(flight), Instant.now().plus(TOKEN_TTL));
            String label = compactLabel(flight);
            lines.append(label).append('\n');
            buttons.add(new TelegramGateway.Button(shortButtonLabel(flight), "sel:" + token));
        }
        if (result.nextCursor() != null) {
            Map<String, Object> pageQuery = new LinkedHashMap<>();
            pageQuery.put("origin", origin);
            pageQuery.put("destination", destination);
            pageQuery.put("direction", direction);
            pageQuery.put("date", date.toString());
            pageQuery.put("timeWindow", timeWindow == null ? "" : timeWindow);
            pageQuery.put("cursor", result.nextCursor());
            UUID pageToken = selections.create(chatId, session.passenger().getId(), version, "PAGE",
                    JSON.writeValueAsString(pageQuery), Instant.now().plus(TOKEN_TTL));
            buttons.add(new TelegramGateway.Button(
                    TelegramMessages.t(session.language(), "more_results"), "more:" + pageToken));
        }
        String text = lines.length() == 0 ? TelegramMessages.t(session.language(), "route_not_found",
                origin, destination, date) : lines.toString().stripTrailing();
        if (result.truncated()) {
            text += "\n" + TelegramMessages.t(session.language(), "limited_results");
        }
        gateway.sendMessage(chatId, text, buttons);
    }

    private void applyPlace(String chatId, TelegramSessionService.Session session, String code) {
        var conversation = session.conversation();
        String origin = conversation.getPendingOriginIata();
        String destination = conversation.getPendingDestinationIata();
        if ("ORIGIN".equals(conversation.getPendingPlaceRole())) {
            origin = code;
        } else if ("DESTINATION".equals(conversation.getPendingPlaceRole())) {
            destination = code;
        }
        sessions.setPendingSearch(session, conversation.getPendingFlightNo(),
                conversation.getPendingDate(), origin, destination, conversation.getPendingDirection(),
                conversation.getPendingTimeWindow(), null, "AWAIT_FLIGHT");
        if (conversation.getPendingDate() == null) {
            gateway.sendMessage(chatId, TelegramMessages.t(session.language(), "choose_date"), List.of(
                    new TelegramGateway.Button(TelegramMessages.t(session.language(), "today"), "date:today"),
                    new TelegramGateway.Button(TelegramMessages.t(session.language(), "tomorrow"), "date:tomorrow"),
                    new TelegramGateway.Button(TelegramMessages.t(session.language(), "date_choose_label"), "date:choose")));
            return;
        }
        executePending(chatId, session);
    }

    private void sendPlaceClarification(String chatId, TelegramSessionService.Session session,
                                        FlightDiscoveryParser.Discovery discovery) {
        List<TelegramGateway.Button> buttons = new ArrayList<>();
        for (String code : discovery.placeCandidates()) {
            buttons.add(new TelegramGateway.Button(code, "place:" + code));
        }
        gateway.sendMessage(chatId, TelegramMessages.t(session.language(), "ambiguous_place"), buttons);
    }

    private String compactLabel(Map<String, Object> flight) {
        String number = textValue(flight.get("operatingFlightNumber"));
        String direction = textValue(flight.get("direction"));
        String other = "ARRIVAL".equals(direction)
                ? textValue(flight.get("originIata")) : textValue(flight.get("destinationIata"));
        String time = localTime(flight);
        String status = textValue(flight.get("status"));
        StringBuilder sb = new StringBuilder(number == null ? "Flight" : number);
        sb.append(' ').append(direction == null ? "" : direction);
        if (other != null) {
            sb.append(' ').append("ARRIVAL".equals(direction) ? "from " : "to ").append(other);
        }
        if (time != null) {
            sb.append("  ").append(time);
        }
        if (status != null) {
            sb.append("  ").append(status);
        }
        return sb.toString().trim();
    }

    private String shortButtonLabel(Map<String, Object> flight) {
        String number = textValue(flight.get("operatingFlightNumber"));
        String time = localTime(flight);
        String label = (number == null ? "flight" : number) + (time == null ? "" : " " + time);
        return label.length() > 64 ? label.substring(0, 64) : label;
    }

    private String localTime(Map<String, Object> flight) {
        String direction = textValue(flight.get("direction"));
        String kind = "ARRIVAL".equals(direction) ? "LANDING" : "OFFBLOCK";
        Object timesValue = flight.get("times");
        if (timesValue instanceof Map<?, ?> times) {
            Object event = times.get(kind);
            if (event instanceof Map<?, ?> ev) {
                Object scheduled = ev.get("scheduled");
                if (scheduled != null) {
                    try {
                        Instant instant = Instant.parse(String.valueOf(scheduled));
                        return DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
                                .withZone(airportZone()).format(instant);
                    } catch (RuntimeException e) {
                        return null;
                    }
                }
            }
        }
        return null;
    }

    private boolean hasPendingFlight(TelegramConversationEntity conversation) {
        return conversation.getPendingFlightNo() != null;
    }

    private boolean hasPendingRoute(TelegramConversationEntity conversation) {
        return conversation.getPendingOriginIata() != null
                && conversation.getPendingDestinationIata() != null;
    }

    private AirportCatalogue.Place resolvePlaceInput(String raw) {
        String code = raw.trim().toUpperCase(Locale.ROOT);
        if (!CODE_ONLY.matcher(code).matches()) {
            return null;
        }
        return catalogue.resolveCode(code);
    }

    private LocalDate parseDateOnly(String raw) {
        String trimmed = raw.trim();
        if (!DATE_ONLY.matcher(trimmed).matches()) {
            return null;
        }
        try {
            return trimmed.length() == 8
                    ? LocalDate.parse(trimmed, DateTimeFormatter.BASIC_ISO_DATE)
                    : LocalDate.parse(trimmed, DateTimeFormatter.ISO_LOCAL_DATE);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private String parseFlightOnly(String raw) {
        String trimmed = raw.trim().toUpperCase(Locale.ROOT);
        if (trimmed.matches("[A-Z0-9]{2,3}\\s?\\d{1,5}[A-Z]?")) {
            return trimmed.replace(" ", "");
        }
        return null;
    }

    private ZoneId airportZone() {
        return ZoneId.of(properties.getTelegram().getTimezone());
    }

    private Map<String, Object> parseMap(String json) {
        try {
            JsonNode node = JSON.readTree(json);
            Map<String, Object> map = new LinkedHashMap<>();
            node.fields().forEachRemaining(entry -> map.put(entry.getKey(), toPlain(entry.getValue())));
            return map;
        } catch (RuntimeException e) {
            return Map.of();
        }
    }

    private Object toPlain(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isTextual()) {
            return node.asString();
        }
        if (node.isBoolean()) {
            return node.asBoolean();
        }
        if (node.isInt()) {
            return node.asInt();
        }
        if (node.isLong()) {
            return node.asLong();
        }
        if (node.isDouble() || node.isFloatingPointNumber()) {
            return node.asDouble();
        }
        return node.toString();
    }

    private String textValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private void send(String chatId, String language, String key, Object... args) {
        gateway.sendMessage(chatId, TelegramMessages.t(language, key, args), List.of());
    }

    private void send(String chatId, String language, String key) {
        gateway.sendMessage(chatId, TelegramMessages.t(language, key), List.of());
    }
}
