package com.cloudnova.airport.passenger.telegram;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.cloudnova.airport.passenger.config.AppProperties;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Exercises the Telegram client against a local fake endpoint only. */
class TelegramApiClientTest {

    private static final String TOKEN = "test-bot-token-not-real";

    private HttpServer server;
    private final AtomicReference<String> requestPath = new AtomicReference<>();
    private final AtomicReference<String> requestBody = new AtomicReference<>();
    private final Logger clientLogger = (Logger) LoggerFactory.getLogger(TelegramApiClient.class);
    private final ListAppender<ILoggingEvent> clientLogs = new ListAppender<>();
    private volatile int responseStatus = 200;
    private volatile String responseBody = "{\"ok\":true,\"result\":{}}";

    @BeforeEach
    void start() throws IOException {
        clientLogs.start();
        clientLogger.addAppender(clientLogs);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requestPath.set(exchange.getRequestURI().getPath());
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(responseStatus, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        clientLogger.detachAppender(clientLogs);
        clientLogs.stop();
        server.stop(0);
    }

    private TelegramApiClient client() {
        AppProperties properties = new AppProperties();
        return new TelegramApiClient(properties, TOKEN,
                "http://127.0.0.1:" + server.getAddress().getPort(), HttpClient.newHttpClient());
    }

    @Test
    void sendsMessageWithInlineButtons() {
        client().sendMessage("42", "Flight KL1234", List.of(
                new TelegramGateway.Button("Confirm", "cf:DEPARTURE")));

        assertTrue(requestPath.get().endsWith("/bot" + TOKEN + "/sendMessage"));
        assertTrue(requestBody.get().contains("\"chat_id\":\"42\""));
        assertTrue(requestBody.get().contains("Flight KL1234"));
        assertTrue(requestBody.get().contains("cf:DEPARTURE"));
    }

    @Test
    void parsesLongPollingUpdates() {
        responseBody = """
                {"ok":true,"result":[
                  {"update_id":10,"message":{"message_id":1,"chat":{"id":42},"text":"/start"}},
                  {"update_id":11,"callback_query":{"id":"cb","data":"lang:nl",
                    "from":{"id":42,"first_name":"Test"},"message":{"chat":{"id":42}}}}
                ]}
                """;
        List<TelegramUpdate> updates = client().getUpdates(0, 1, 50);

        assertEquals(2, updates.size());
        assertEquals("/start", updates.get(0).message().text());
        assertEquals("42", updates.get(0).message().chat().ref());
        assertEquals("lang:nl", updates.get(1).callback().data());
        assertEquals("42", updates.get(1).callback().chat().ref());
        assertTrue(requestBody.get().contains("\"timeout\":1"));
        assertFalse(requestBody.get().contains("\"offset\""));
    }

    @Test
    void parsesVoiceAndLargestPhoto() {
        responseBody = """
                {"ok":true,"result":[
                  {"update_id":12,"message":{"message_id":2,"chat":{"id":42},
                    "voice":{"file_id":"v1","file_unique_id":"vu1","duration":7,
                             "mime_type":"audio/ogg","file_size":1234}}},
                  {"update_id":13,"message":{"message_id":3,"chat":{"id":42},
                    "photo":[{"file_id":"small","file_unique_id":"s","width":90,"height":90,"file_size":10},
                             {"file_id":"large","file_unique_id":"l","width":1280,"height":720,"file_size":90000}]}}
                ]}
                """;
        List<TelegramUpdate> updates = client().getUpdates(0, 1, 50);

        assertEquals(7, updates.get(0).message().voice().durationSeconds());
        assertEquals("audio/ogg", updates.get(0).message().voice().mimeType());
        assertEquals(1234L, updates.get(0).message().voice().fileSize());
        assertEquals("large", updates.get(1).message().photo().fileId());
        assertEquals(1280, updates.get(1).message().photo().width());
        assertEquals(720, updates.get(1).message().photo().height());
    }
    @Test
    void mapsRateLimitWithRetryAfter() {
        responseStatus = 429;
        responseBody = "{\"ok\":false,\"error_code\":429,\"parameters\":{\"retry_after\":7}}";

        TelegramException e = assertThrows(TelegramException.class,
                () -> client().sendMessage("42", "text", List.of()));
        assertEquals(TelegramException.Kind.RATE_LIMITED, e.kind());
        assertEquals(Duration.ofSeconds(7), e.retryAfter());
        assertFalse(e.getMessage().contains(TOKEN));
    }

    @Test
    void mapsBlockedUser() {
        responseStatus = 403;
        responseBody = "{\"ok\":false,\"error_code\":403,\"description\":\"bot was blocked\"}";

        TelegramException e = assertThrows(TelegramException.class,
                () -> client().sendMessage("42", "text", List.of()));
        assertEquals(TelegramException.Kind.BLOCKED, e.kind());
        assertFalse(e.getMessage().contains(TOKEN));
    }

    @Test
    void networkFailureNeverLeaksToken() throws IOException {
        AppProperties properties = new AppProperties();
        TelegramApiClient client = new TelegramApiClient(properties, TOKEN,
                "http://127.0.0.1:" + closedPort(), HttpClient.newHttpClient());

        TelegramException e = assertThrows(TelegramException.class,
                () -> client.sendMessage("42", "text", List.of()));
        assertEquals(TelegramException.Kind.RETRYABLE, e.kind());
        assertFalse(e.getMessage().contains(TOKEN));
    }

    @Test
    void transportFailureLogsSafeClassChainAndMethod() throws IOException {
        AppProperties properties = new AppProperties();
        TelegramApiClient client = new TelegramApiClient(properties, TOKEN,
                "http://127.0.0.1:" + closedPort(), HttpClient.newHttpClient());

        assertThrows(TelegramException.class,
                () -> client.sendMessage("42", "text", List.of()));

        String logged = clientLogs.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .collect(Collectors.joining("\n"));
        assertThat(logged)
                .contains("Telegram sendMessage transport failed at send:")
                .containsPattern("java\\.(net|io)\\.[A-Za-z0-9_.$]+")
                .doesNotContain(TOKEN)
                .doesNotContain("127.0.0.1")
                .doesNotContain("http://")
                .doesNotContain("Connection refused");
    }

    @Test
    void requestTimeoutIsLongerThanLongPoll() {
        assertThat(TelegramApiClient.requestTimeoutSeconds(10))
                .isEqualTo(25)
                .isGreaterThan(10);
    }

    private int closedPort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
