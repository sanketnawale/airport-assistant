package com.cloudnova.airport.passenger.telegram;

import com.cloudnova.airport.passenger.config.AppProperties;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TelegramMediaDownloadTest {

    private static final String TOKEN = "test-bot-token-not-real";
    private static final byte[] MEDIA = "voice-bytes".getBytes(StandardCharsets.UTF_8);

    private HttpServer server;
    private Path target;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/bot" + TOKEN + "/getFile", exchange -> {
            byte[] body = """
                    {"ok":true,"result":{"file_path":"voice/file_1.ogg"}}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/file/bot" + TOKEN + "/voice/file_1.ogg", exchange -> {
            exchange.sendResponseHeaders(200, MEDIA.length);
            exchange.getResponseBody().write(MEDIA);
            exchange.close();
        });
        server.start();
        target = Files.createTempFile("telegram-download-", ".bin");
        Files.deleteIfExists(target);
    }

    @AfterEach
    void stop() throws Exception {
        Files.deleteIfExists(target);
        server.stop(0);
    }

    private TelegramApiClient client() {
        return new TelegramApiClient(new AppProperties(), TOKEN,
                "http://127.0.0.1:" + server.getAddress().getPort(), HttpClient.newHttpClient());
    }

    @Test
    void downloadsToThePrivateTarget() throws Exception {
        long bytes = client().download("file-1", target, 1024);

        assertThat(bytes).isEqualTo(MEDIA.length);
        assertThat(Files.readAllBytes(target)).isEqualTo(MEDIA);
    }

    @Test
    void deletesTargetWhenTheLimitIsExceeded() {
        assertThatThrownBy(() -> client().download("file-1", target, 3))
                .isInstanceOf(TelegramException.class);
        assertThat(Files.exists(target)).isFalse();
    }
}
