package com.cloudnova.airport.passenger.service;

import com.cloudnova.airport.passenger.config.AppProperties;
import com.cloudnova.airport.passenger.domain.ChannelIdentityEntity;
import com.cloudnova.airport.passenger.domain.DeliveryTaskEntity;
import com.cloudnova.airport.passenger.domain.FlightSubscriptionEntity;
import com.cloudnova.airport.passenger.domain.ReceivedEventEntity;
import com.cloudnova.airport.passenger.repo.ChannelIdentityRepository;
import com.cloudnova.airport.passenger.repo.DeliveryTaskRepository;
import com.cloudnova.airport.passenger.repo.FlightSubscriptionRepository;
import com.cloudnova.airport.passenger.repo.ReceivedEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Ingest of durable flight events from the flight-service. Upstream delivery
 * is at-least-once; eventId deduplication makes consumption idempotent. The
 * received_event insert and the delivery task creation happen in one
 * transaction, so a duplicate event produces no duplicate deliveries.
 */
@Service
public class NotificationIngestService {

    private static final Logger LOG = LoggerFactory.getLogger(NotificationIngestService.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final ReceivedEventRepository receivedEvents;
    private final FlightSubscriptionRepository subscriptions;
    private final ChannelIdentityRepository channelIdentities;
    private final DeliveryTaskRepository deliveryTasks;
    private final AppProperties properties;

    public NotificationIngestService(ReceivedEventRepository receivedEvents,
                                     FlightSubscriptionRepository subscriptions,
                                     ChannelIdentityRepository channelIdentities,
                                     DeliveryTaskRepository deliveryTasks,
                                     AppProperties properties) {
        this.receivedEvents = receivedEvents;
        this.subscriptions = subscriptions;
        this.channelIdentities = channelIdentities;
        this.deliveryTasks = deliveryTasks;
        this.properties = properties;
    }

    /**
     * Outcome of one ingest call. A quarantined event was stored for
     * inspection but produced no delivery; it must never be counted as a
     * successful notification.
     */
    public record IngestResult(boolean newEvent, boolean routed, boolean quarantined, int deliveryTasks) {
    }

    @Transactional
    public IngestResult ingest(UUID eventId, String tenantId, JsonNode payload) {
        if (receivedEvents.existsById(eventId)) {
            LOG.debug("Duplicate event {} ignored", eventId);
            return new IngestResult(false, false, false, 0);
        }

        String providerId = text(payload, "providerId");
        String providerFlightId = text(payload, "providerFlightId");
        String scheduledDate = text(payload, "scheduledDate");
        List<String> missing = new ArrayList<>();
        if (providerId == null) {
            missing.add("providerId");
        }
        if (providerFlightId == null) {
            missing.add("providerFlightId");
        }
        if (scheduledDate == null) {
            missing.add("scheduledDate");
        }

        // Unroutable events are quarantined, not dropped and not acknowledged
        // as delivered: they stay inspectable and can be replayed after the
        // producer bug is fixed. A 4xx would only cause endless upstream
        // retries of the same broken payload.
        String quarantineReason = null;
        LocalDate date = null;
        if (!missing.isEmpty()) {
            quarantineReason = "missing routing fields: " + String.join(", ", missing);
        }
        else {
            try {
                date = LocalDate.parse(scheduledDate);
            }
            catch (java.time.format.DateTimeParseException e) {
                quarantineReason = "invalid scheduledDate: " + scheduledDate;
            }
        }

        ReceivedEventEntity stored = new ReceivedEventEntity();
        stored.setId(eventId);
        stored.setTenantId(tenantId);
        stored.setPayload(payload.toString());
        stored.setQuarantined(quarantineReason != null);
        stored.setQuarantineReason(quarantineReason);
        receivedEvents.save(stored);

        if (quarantineReason != null) {
            LOG.warn("Event {} quarantined: {}", eventId, quarantineReason);
            return new IngestResult(true, false, true, 0);
        }

        List<FlightSubscriptionEntity> matches = subscriptions
                .findByTenantIdAndProviderIdAndScheduledDateAndCancelledAtIsNull(
                        tenantId, providerId, date)
                .stream()
                .filter(s -> s.getProviderFlightId().equals(providerFlightId))
                .toList();

        String message = renderMessage(payload);

        List<DeliveryTaskEntity> tasks = new ArrayList<>();
        for (FlightSubscriptionEntity subscription : matches) {
            List<ChannelIdentityEntity> channels = channelIdentities.findByPassengerId(subscription.getPassengerId());
            for (ChannelIdentityEntity channel : channels) {
                DeliveryTaskEntity task = new DeliveryTaskEntity();
                task.setId(UUID.randomUUID());
                task.setEventId(eventId);
                task.setSubscriptionId(subscription.getId());
                task.setChannel(channel.getChannel().name());
                task.setMessage(message);
                task.setAttempts(0);
                task.setNextAttemptAt(Instant.now());
                tasks.add(task);
            }
        }
        deliveryTasks.saveAll(tasks);
        LOG.debug("Event {} created {} delivery tasks", eventId, tasks.size());
        return new IngestResult(true, true, false, tasks.size());
    }

    private String text(JsonNode payload, String field) {
        String value = payload.path(field).asString(null);
        return value == null || value.isBlank() ? null : value;
    }

    /**
     * Message rendering is deliberately simple and safe here: no passenger
     * personal data, no channel markup, no raw ticket content. Optional
     * simulation label comes from trusted configuration, never from the event.
     */
    private String renderMessage(JsonNode payload) {
        JsonNode occurrence = payload.path("occurrence");
        String flightNo = payload.path("operatingFlightNumber").asString("flight");
        String direction = occurrence.path("direction").asString(payload.path("direction").asString(""));
        String status = occurrence.path("status").asString(null);
        String terminal = occurrence.path("terminal").asString(null);
        String gate = occurrence.path("gate").asString(null);

        StringBuilder sb = new StringBuilder();
        String label = properties.getTelegram().getSimulatedLabel();
        if (label != null && !label.isBlank()) {
            sb.append(label.trim()).append('\n');
        }
        sb.append("Flight ").append(flightNo);
        if (!direction.isBlank()) {
            sb.append(' ').append(direction);
        }
        sb.append('\n');
        if (status != null) {
            sb.append("Status: ").append(humanStatus(status)).append('\n');
        }
        if (terminal != null) {
            sb.append("Terminal: ").append(terminal).append('\n');
        }
        if (gate != null) {
            sb.append("Gate: ").append(gate).append('\n');
        }
        String scheduled = formatTime(occurrence, direction, "scheduled");
        String estimated = formatTime(occurrence, direction, "estimated");
        if (scheduled != null) {
            sb.append("Scheduled: ").append(scheduled).append('\n');
        }
        if (estimated != null) {
            sb.append("Estimated: ").append(estimated).append('\n');
        }
        List<String> changed = changes(payload.path("changes"));
        if (!changed.isEmpty()) {
            sb.append("Changed: ").append(String.join(", ", changed)).append('\n');
        }
        sb.append("All times airport local (")
                .append(properties.getTelegram().getTimezone()).append(").");
        return sb.toString();
    }

    private String formatTime(JsonNode occurrence, String direction, String field) {
        String kind = "ARRIVAL".equals(direction) ? "LANDING" : "OFFBLOCK";
        String raw = occurrence.path("times").path(kind).path(field).asString(null);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            Instant instant = Instant.parse(raw);
            ZoneId zone = ZoneId.of(properties.getTelegram().getTimezone());
            return DateTimeFormatter.ofPattern("EEE d MMM yyyy, HH:mm z", Locale.ENGLISH)
                    .withZone(zone).format(instant);
        } catch (java.time.DateTimeException e) {
            return null;
        }
    }

    private List<String> changes(JsonNode changes) {
        List<String> out = new ArrayList<>();
        if (changes.isArray()) {
            changes.forEach(node -> {
                String value = node.asString(null);
                if (value != null && !value.isBlank()) {
                    out.add(value.replace('_', ' '));
                }
            });
        }
        return out;
    }

    private String humanStatus(String status) {
        return status.replace('_', ' ').toLowerCase(Locale.ROOT);
    }
}
