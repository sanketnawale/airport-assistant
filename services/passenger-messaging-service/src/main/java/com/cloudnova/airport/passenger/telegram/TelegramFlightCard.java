package com.cloudnova.airport.passenger.telegram;

import com.cloudnova.airport.passenger.config.AppProperties;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;

/** Formats the flight card and notification copy from canonical view fields. */
@Component
public class TelegramFlightCard {

    private final AppProperties properties;

    public TelegramFlightCard(AppProperties properties) {
        this.properties = properties;
    }

    public String render(Map<String, Object> flight, String language) {
        String lang = TelegramMessages.normalise(language);
        String direction = text(flight.get("direction"));
        boolean arrival = "ARRIVAL".equals(direction);
        String number = text(flight.get("operatingFlightNumber"));
        String date = text(flight.get("scheduledDate"));
        String origin = text(flight.get("originIata"));
        String destination = text(flight.get("destinationIata"));
        String airport = properties.getTelegram().getAirportIata();

        String from = arrival ? (origin != null ? origin : "?") : airport;
        String to = arrival ? airport : (destination != null ? destination : "?");

        StringBuilder sb = new StringBuilder();
        sb.append(number == null ? "Flight" : number).append(' ')
                .append(TelegramMessages.t(lang,
                        arrival ? "direction_arrival" : "direction_departure"))
                .append('\n');
        sb.append(from).append(" -> ").append(to).append('\n');
        sb.append(properties.getTelegram().getAirportName()).append('\n');
        if (date != null) {
            sb.append(date).append('\n');
        }
        String status = text(flight.get("status"));
        String sourceStatus = text(flight.get("sourceStatus"));
        if (status != null) {
            sb.append(TelegramMessages.t(lang, "status")).append(": ")
                    .append(humanStatus(status));
            if (sourceStatus != null && !sourceStatus.equals(status)) {
                sb.append(" (").append(sourceStatus).append(')');
            }
            sb.append('\n');
        }
        String freshness = text(flight.get("freshness"));
        if (freshness != null) {
            sb.append(TelegramMessages.t(lang, "freshness")).append(": ")
                    .append(freshnessText(lang, freshness)).append('\n');
        }
        appendField(sb, TelegramMessages.t(lang, "terminal"), text(flight.get("terminal")));
        appendField(sb, TelegramMessages.t(lang, "gate"), text(flight.get("gate")));
        if (arrival) {
            appendField(sb, TelegramMessages.t(lang, "belt"), text(flight.get("baggageBelt")));
        }
        String kind = arrival ? "LANDING" : "OFFBLOCK";
        Map<String, Object> times = map(flight.get("times"));
        Map<String, Object> event = map(times.get(kind));
        appendTime(sb, lang, "scheduled", text(event.get("scheduled")));
        appendTime(sb, lang, "estimated", text(event.get("estimated")));
        sb.append(TelegramMessages.t(lang, "all_times",
                properties.getTelegram().getTimezone()));
        return sb.toString();
    }

    public String compact(Map<String, Object> flight, String language) {
        String lang = TelegramMessages.normalise(language);
        String direction = text(flight.get("direction"));
        boolean arrival = "ARRIVAL".equals(direction);
        String number = text(flight.get("operatingFlightNumber"));
        String date = text(flight.get("scheduledDate"));
        StringBuilder sb = new StringBuilder(number == null ? "Flight" : number);
        if (direction != null) {
            sb.append(' ').append(TelegramMessages.t(lang,
                    arrival ? "direction_arrival" : "direction_departure"));
        }
        if (date != null) {
            sb.append(" - ").append(date);
        }
        sb.append(" (").append(properties.getTelegram().getTimezone()).append(')');
        return sb.toString();
    }

    private void appendField(StringBuilder sb, String label, String value) {
        if (value != null && !value.isBlank()) {
            sb.append(label).append(": ").append(value).append('\n');
        }
    }

    private void appendTime(StringBuilder sb, String lang, String key, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        String formatted = format(value, lang);
        if (formatted != null) {
            sb.append(TelegramMessages.t(lang, key)).append(": ").append(formatted).append('\n');
        }
    }

    private String format(String instant, String lang) {
        try {
            ZoneId zone = ZoneId.of(properties.getTelegram().getTimezone());
            return DateTimeFormatter.ofPattern("EEE d MMM yyyy, HH:mm z",
                            TelegramMessages.locale(lang))
                    .withZone(zone)
                    .format(Instant.parse(instant));
        } catch (java.time.DateTimeException e) {
            return null;
        }
    }

    private String humanStatus(String status) {
        return status.replace('_', ' ').toLowerCase(Locale.ROOT);
    }

    private String freshnessText(String lang, String freshness) {
        String key = "freshness_" + freshness.toLowerCase(Locale.ROOT);
        String text = TelegramMessages.t(lang, key);
        return key.equals(text) ? freshness.replace('_', ' ').toLowerCase(Locale.ROOT) : text;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> map(Object value) {
        return value instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    private String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
