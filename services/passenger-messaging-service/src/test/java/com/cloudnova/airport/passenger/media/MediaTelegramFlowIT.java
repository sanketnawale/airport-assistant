package com.cloudnova.airport.passenger.media;

import com.cloudnova.airport.passenger.config.AppProperties;
import com.cloudnova.airport.passenger.repo.ChannelIdentityRepository;
import com.cloudnova.airport.passenger.repo.FlightSubscriptionRepository;
import com.cloudnova.airport.passenger.repo.MediaJobRepository;
import com.cloudnova.airport.passenger.repo.PassengerRepository;
import com.cloudnova.airport.passenger.repo.TelegramConversationRepository;
import com.cloudnova.airport.passenger.telegram.TelegramApiClient;
import com.cloudnova.airport.passenger.telegram.TelegramGateway;
import com.cloudnova.airport.passenger.telegram.TelegramMediaHandler;
import com.cloudnova.airport.passenger.telegram.TelegramSessionService;
import com.cloudnova.airport.passenger.telegram.TelegramUpdate;
import com.cloudnova.airport.passenger.telegram.TelegramUpdateHandler;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.EnabledIfDockerAvailable;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfDockerAvailable
@SpringBootTest(properties = {
        "app.internal-token=passenger-test-token",
        "app.jwt-jwk-set-uri=http://localhost:19999/jwks",
        "app.flight-service-base-url=http://127.0.0.1:18093",
        "app.delivery.worker-ms=3600000",
        "app.telegram.enabled=false",
        "app.telegram.api-base-url=http://127.0.0.1:18095",
        "app.telegram.tenant-id=ams-demo",
        "app.telegram.provider-id=mock-alpha",
        "app.telegram.airport-iata=AMS",
        "app.telegram.airport-name=Amsterdam Airport Schiphol",
        "app.telegram.timezone=Europe/Amsterdam",
        "app.telegram-token-env-var=IT_UNSET_TELEGRAM_BOT_TOKEN",
        "app.media.enabled=true",
        "app.media.processing-service-url=http://127.0.0.1:18094",
        "app.media.worker-interval-ms=3600000",
        "app.media.cleanup-interval-ms=3600000",
        "app.media.max-download-bytes=1000000",
        "app.media.temp-dir=target/media-it"
})
@Import(MediaTelegramFlowIT.TestClients.class)
class MediaTelegramFlowIT {

    private static final String BOT_TOKEN = "test-bot-token";
    private static final List<String> SENT = new CopyOnWriteArrayList<>();
    private static final AtomicReference<String> AI_TOKEN = new AtomicReference<>();
    private static final AtomicReference<String> FLIGHT_TOKEN = new AtomicReference<>();
    private static final AtomicReference<String> FLIGHT_REQUEST = new AtomicReference<>();
    private static final AtomicReference<String> AI_TEXT = new AtomicReference<>();
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static HttpServer telegram;
    private static HttpServer ai;
    private static HttpServer flight;

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer(
            DockerImageName.parse("postgres:17-alpine"));

    @TestConfiguration
    static class TestClients {
        @Bean
        @Primary
        TelegramApiClient testTelegramApiClient(AppProperties properties) {
            return new TelegramApiClient(properties, BOT_TOKEN,
                    properties.getTelegram().getApiBaseUrl(), HttpClient.newHttpClient());
        }

        @Bean
        @Primary
        MediaProcessingClient testMediaProcessingClient(AppProperties properties) {
            return new MediaProcessingClient(properties, "test-media-token");
        }
    }

    @Autowired
    TelegramUpdateHandler handler;

    @Autowired
    TelegramMediaHandler mediaHandler;

    @Autowired
    MediaJobWorker worker;

    @Autowired
    TelegramSessionService sessions;

    @Autowired
    MediaJobRepository jobs;

    @Autowired
    NamedParameterJdbcTemplate jdbc;

    @Autowired
    TelegramConversationRepository conversations;

    @Autowired
    ChannelIdentityRepository identities;

    @Autowired
    PassengerRepository passengers;

    @Autowired
    FlightSubscriptionRepository subscriptions;

    @BeforeAll
    static void startFakes() throws Exception {
        telegram = HttpServer.create(new InetSocketAddress("127.0.0.1", 18095), 0);
        telegram.createContext("/bot" + BOT_TOKEN + "/getFile", exchange -> {
            respond(exchange, """
                    {"ok":true,"result":{"file_path":"voice/test.ogg"}}
                    """);
        });
        telegram.createContext("/file/bot" + BOT_TOKEN + "/voice/test.ogg", exchange -> {
            byte[] body = "synthetic-voice-bytes".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        telegram.createContext("/bot" + BOT_TOKEN + "/sendMessage", exchange -> {
            SENT.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(exchange, "{\"ok\":true,\"result\":{}}");
        });
        telegram.start();

        ai = HttpServer.create(new InetSocketAddress("127.0.0.1", 18094), 0);
        ai.createContext("/v1/process", exchange -> {
            AI_TOKEN.set(exchange.getRequestHeaders().getFirst("X-Media-Token"));
            String text = AI_TEXT.get() == null
                    ? "FLIGHT KL1234 DATE 16 NOV 2026 DEPARTURE" : AI_TEXT.get();
            respond(exchange, "{\"status\":\"ok\",\"text\":\"" + text.replace("\\", "\\\\")
                    .replace("\"", "\\\"") + "\"}");
        });
        ai.start();

        flight = HttpServer.create(new InetSocketAddress("127.0.0.1", 18093), 0);
        flight.createContext("/internal/flights/search", exchange -> {
            FLIGHT_TOKEN.set(exchange.getRequestHeaders().getFirst("X-Internal-Token"));
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            FLIGHT_REQUEST.set(body);
            JsonNode request = JSON.readTree(body);
            String flightNumber = request.path("operatingFlightNumber").asString("KL1234");
            String date = request.path("scheduledDate").asString("2026-11-16");
            String direction = request.path("direction").asString("DEPARTURE");
            respond(exchange, """
                    [{"operatingFlightNumber":"%s","scheduledDate":"%s",
                      "direction":"%s","originIata":"AMS","destinationIata":"BCN",
                      "status":"SCHEDULED","sourceStatus":"SCH","freshness":"CURRENT",
                      "terminal":"1","gate":"D12","times":{}}]
                    """.formatted(flightNumber, date, direction));
        });
        flight.start();
    }

    @AfterAll
    static void stopFakes() {
        if (telegram != null) telegram.stop(0);
        if (ai != null) ai.stop(0);
        if (flight != null) flight.stop(0);
    }

    @BeforeEach
    void clean() {
        jdbc.getJdbcOperations().update("delete from passengers.media_worker_state");
        jobs.deleteAll();
        subscriptions.deleteAll();
        conversations.deleteAll();
        identities.deleteAll();
        passengers.deleteAll();
        SENT.clear();
        AI_TOKEN.set(null);
        FLIGHT_TOKEN.set(null);
        FLIGHT_REQUEST.set(null);
        AI_TEXT.set("FLIGHT KL1234 DATE 16 NOV 2026 DEPARTURE");
    }

    @Test
    void voiceNoteIsProcessedThroughTheDurableQueueAndOnlyShowsAConfirmationCard() {
        var session = sessions.start("42", "Test passenger");
        sessions.setLanguage(session, "en");
        TelegramUpdate.Message voice = new TelegramUpdate.Message(1,
                new TelegramUpdate.Chat(42), null, null,
                new TelegramUpdate.Voice("voice-1", "unique-1", 5, "audio/ogg", 100L), null);

        handler.handle(new TelegramUpdate(1001, voice, null));

        assertThat(jobs.count()).isEqualTo(1);
        assertThat(SENT).anyMatch(message -> message.contains("processing"));

        assertThat(worker.processOne()).isTrue();

        var job = jobs.findAll().get(0);
        assertThat(job.getStatus()).isEqualTo(com.cloudnova.airport.passenger.domain.MediaJobEntity.Status.COMPLETED);
        assertThat(AI_TOKEN.get()).isEqualTo("test-media-token");
        assertThat(FLIGHT_TOKEN.get()).isEqualTo("passenger-test-token");
        assertThat(SENT).anyMatch(message -> message.contains("KL1234")
                && message.contains("cf:DEPARTURE"));
        assertThat(subscriptions.count()).isZero();

        var current = conversations.findById("42").orElseThrow();
        assertThat(current.getPendingFlightNo()).isEqualTo("KL1234");
        assertThat(current.getPendingDirection()).isEqualTo("DEPARTURE");
    }

    @Test
    void cancellationBeforeProcessingDropsTheJobAndSendsNoCard() {
        var session = sessions.start("43", "Test passenger");
        sessions.setLanguage(session, "en");
        TelegramUpdate.Message voice = new TelegramUpdate.Message(1,
                new TelegramUpdate.Chat(43), null, null,
                new TelegramUpdate.Voice("voice-2", "unique-2", 5, "audio/ogg", 100L), null);

        handler.handle(new TelegramUpdate(1002, voice, null));
        mediaHandler.cancelPending("43");
        SENT.clear();

        assertThat(worker.processOne()).isFalse();
        assertThat(SENT).noneMatch(message -> message.contains("KL1234"));
        assertThat(subscriptions.count()).isZero();
    }

    @Test
    void voiceFlightThenDateReplySearchesThePendingFlight() {
        var session = sessions.start("44", "Test passenger");
        sessions.setLanguage(session, "en");
        AI_TEXT.set("Flight KL1607");
        TelegramUpdate.Message voice = new TelegramUpdate.Message(1,
                new TelegramUpdate.Chat(44), null, null,
                new TelegramUpdate.Voice("voice-44", "unique-44", 5, "audio/ogg", 100L), null);
        handler.handle(new TelegramUpdate(2001, voice, null));
        assertThat(jobs.count()).isEqualTo(1);
        assertThat(worker.processOne()).isTrue();

        var afterMedia = conversations.findById("44").orElseThrow();
        assertThat(afterMedia.getPendingFlightNo()).isEqualTo("KL1607");
        assertThat(afterMedia.getPendingDate()).isNull();
        assertThat(afterMedia.getState()).isEqualTo("AWAIT_MEDIA_DETAILS");

        handler.handle(new TelegramUpdate(2002, new TelegramUpdate.Message(2,
                new TelegramUpdate.Chat(44), "20261122"), null));

        assertThat(FLIGHT_REQUEST.get()).contains("\"operatingFlightNumber\":\"KL1607\"")
                .contains("\"scheduledDate\":\"2026-11-22\"");
        assertThat(SENT).anyMatch(message -> message.contains("KL1607")
                && message.contains("cf:"));
        assertThat(subscriptions.count()).isZero();
    }

    @Test
    void voiceDateThenFlightReplySearchesThePendingDate() {
        var session = sessions.start("45", "Test passenger");
        sessions.setLanguage(session, "en");
        AI_TEXT.set("Date 16 November 2026");
        TelegramUpdate.Message voice = new TelegramUpdate.Message(1,
                new TelegramUpdate.Chat(45), null, null,
                new TelegramUpdate.Voice("voice-45", "unique-45", 5, "audio/ogg", 100L), null);
        handler.handle(new TelegramUpdate(2003, voice, null));
        assertThat(jobs.count()).isEqualTo(1);
        assertThat(worker.processOne()).isTrue();

        var afterMedia = conversations.findById("45").orElseThrow();
        assertThat(afterMedia.getPendingDate()).isEqualTo(java.time.LocalDate.parse("2026-11-16"));
        assertThat(afterMedia.getPendingFlightNo()).isNull();
        assertThat(afterMedia.getState()).isEqualTo("AWAIT_MEDIA_DETAILS");

        handler.handle(new TelegramUpdate(2004, new TelegramUpdate.Message(2,
                new TelegramUpdate.Chat(45), "KL1607"), null));

        assertThat(FLIGHT_REQUEST.get()).contains("\"operatingFlightNumber\":\"KL1607\"")
                .contains("\"scheduledDate\":\"2026-11-16\"");
        assertThat(SENT).anyMatch(message -> message.contains("KL1607")
                && message.contains("cf:"));
        assertThat(subscriptions.count()).isZero();
    }
    private static void respond(com.sun.net.httpserver.HttpExchange exchange, String json)
            throws java.io.IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }
}
