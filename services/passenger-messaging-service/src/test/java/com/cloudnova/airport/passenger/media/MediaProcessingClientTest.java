package com.cloudnova.airport.passenger.media;

import com.cloudnova.airport.passenger.config.AppProperties;
import com.cloudnova.airport.passenger.domain.MediaJobEntity;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class MediaProcessingClientTest {

    private HttpServer server;
    private Path file;
    private final AtomicReference<String> token = new AtomicReference<>();
    private volatile int status = 200;
    private volatile String body = "{\"status\":\"ok\",\"text\":\"FLIGHT KL1234\"}";

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/process", exchange -> {
            token.set(exchange.getRequestHeaders().getFirst("X-Media-Token"));
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        file = Files.createTempFile("media-client-", ".bin");
        Files.writeString(file, "synthetic");
    }

    @AfterEach
    void stop() throws Exception {
        Files.deleteIfExists(file);
        server.stop(0);
    }

    private MediaProcessingClient client() {
        AppProperties properties = new AppProperties();
        properties.getMedia().setProcessingServiceUrl(
                "http://127.0.0.1:" + server.getAddress().getPort());
        properties.getMedia().setConnectTimeoutSeconds(1);
        properties.getMedia().setProcessingTimeoutSeconds(2);
        return new MediaProcessingClient(properties, "media-token");
    }

    @Test
    void sendsTheServiceTokenAndParsesText() {
        var result = client().process(file, MediaJobEntity.Kind.PHOTO);

        assertThat(result.status()).isEqualTo(MediaProcessingClient.Status.OK);
        assertThat(result.text()).isEqualTo("FLIGHT KL1234");
        assertThat(token.get()).isEqualTo("media-token");
    }

    @Test
    void mapsValidationAndOutageStatuses() {
        status = 422;
        assertThat(client().process(file, MediaJobEntity.Kind.PHOTO).status())
                .isEqualTo(MediaProcessingClient.Status.PERMANENT);

        status = 503;
        assertThat(client().process(file, MediaJobEntity.Kind.PHOTO).status())
                .isEqualTo(MediaProcessingClient.Status.RETRYABLE);
    }

    @Test
    void mapsNoSpeechAndUnreadable() {
        body = "{\"status\":\"no_speech\"}";
        assertThat(client().process(file, MediaJobEntity.Kind.VOICE).status())
                .isEqualTo(MediaProcessingClient.Status.NO_SPEECH);

        body = "{\"status\":\"unreadable\"}";
        assertThat(client().process(file, MediaJobEntity.Kind.PHOTO).status())
                .isEqualTo(MediaProcessingClient.Status.UNREADABLE);
    }
}
