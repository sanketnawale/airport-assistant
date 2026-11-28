package com.cloudnova.airport.passenger.telegram;

import com.cloudnova.airport.passenger.config.AppProperties;
import org.slf4j.Logger;
import org.springframework.beans.factory.annotation.Autowired;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Telegram Bot API client using long polling. The token is only ever placed in
 * the request URI; it is never logged, echoed in an exception message, or
 * persisted. Low-level exceptions are replaced with safe typed errors.
 */
@Component
public class TelegramApiClient implements TelegramGateway, TelegramMediaDownloader {

    private static final Logger LOG = LoggerFactory.getLogger(TelegramApiClient.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern SAFE_FILE_PATH = Pattern.compile("[A-Za-z0-9/_.-]{1,500}");
    static final int REQUEST_TIMEOUT_MARGIN_SECONDS = 15;

    private final AppProperties properties;
    private final String fixedToken;
    private final String apiBaseUrl;
    private final HttpClient http;

    @Autowired
    public TelegramApiClient(AppProperties properties) {
        this(properties, null, properties.getTelegram().getApiBaseUrl(), HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build());
    }

    /** Visible for tests: a fake base URL and explicit token, no environment. */
    public TelegramApiClient(AppProperties properties, String token, String apiBaseUrl, HttpClient http) {
        this.properties = properties;
        this.fixedToken = token;
        this.apiBaseUrl = stripTrailingSlash(apiBaseUrl);
        this.http = http;
    }

    @Override
    public boolean isConfigured() {
        String token = token();
        return token != null && !token.isBlank();
    }

    @Override
    public List<TelegramUpdate> getUpdates(long offset, int timeoutSeconds, int limit) {
        Map<String, Object> body = new LinkedHashMap<>();
        if (offset > 0) {
            body.put("offset", offset);
        }
        body.put("timeout", timeoutSeconds);
        body.put("limit", limit);
        body.put("allowed_updates", List.of("message", "callback_query"));
        JsonNode result = call("getUpdates", body, Duration.ofSeconds(requestTimeoutSeconds(timeoutSeconds)));
        List<TelegramUpdate> updates = new ArrayList<>();
        if (result.isArray()) {
            for (JsonNode node : result) {
                updates.add(parseUpdate(node));
            }
        }
        return updates;
    }

    @Override
    public void sendMessage(String chatId, String text, List<Button> buttons) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("chat_id", chatId);
        body.put("text", text);
        body.put("disable_web_page_preview", true);
        if (buttons != null && !buttons.isEmpty()) {
            List<List<Map<String, String>>> rows = buttons.stream()
                    .map(b -> List.of(Map.of("text", b.text(), "callback_data", b.callbackData())))
                    .toList();
            body.put("reply_markup", Map.of("inline_keyboard", rows));
        }
        call("sendMessage", body, Duration.ofSeconds(20));
    }

    @Override
    public void answerCallback(String callbackId, String text) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("callback_query_id", callbackId);
        if (text != null && !text.isBlank()) {
            body.put("text", text);
            body.put("show_alert", false);
        }
        call("answerCallbackQuery", body, Duration.ofSeconds(15));
    }

    @Override
    public long download(String fileId, Path target, long maxBytes) {
        if (fileId == null || fileId.isBlank() || target == null || maxBytes <= 0) {
            throw new TelegramException(TelegramException.Kind.PERMANENT, 0, null,
                    "Telegram media download rejected");
        }
        JsonNode result = call("getFile", Map.of("file_id", fileId), Duration.ofSeconds(20));
        String filePath = result.path("file_path").asString(null);
        if (filePath == null || !SAFE_FILE_PATH.matcher(filePath).matches()
                || filePath.contains("..")) {
            throw new TelegramException(TelegramException.Kind.PERMANENT, 0, null,
                    "Telegram returned an invalid file path");
        }
        String token = token();
        if (token == null || token.isBlank()) {
            throw new TelegramException(TelegramException.Kind.PERMANENT, 0, null,
                    "Telegram is not configured");
        }
        URI uri = URI.create(apiBaseUrl + "/file/bot" + token + "/" + filePath);
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(45))
                .GET()
                .build();
        HttpResponse<InputStream> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TelegramException(TelegramException.Kind.RETRYABLE, 0, null,
                    "Telegram media download interrupted");
        } catch (IOException | RuntimeException e) {
            LOG.warn("Telegram media download transport failed at send: {}", exceptionClassChain(e));
            throw new TelegramException(TelegramException.Kind.RETRYABLE, 0, null,
                    "Telegram media download failed");
        }
        if (response.statusCode() != 200) {
            try {
                response.body().close();
            } catch (IOException ignored) {
            }
            throw new TelegramException(TelegramException.Kind.RETRYABLE,
                    response.statusCode(), null, "Telegram media download failed");
        }
        long total = 0;
        try (InputStream in = response.body();
             OutputStream out = Files.newOutputStream(target,
                     StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                     StandardOpenOption.WRITE)) {
            byte[] buffer = new byte[16_384];
            int read;
            while ((read = in.read(buffer)) >= 0) {
                if (read == 0) {
                    continue;
                }
                total += read;
                if (total > maxBytes) {
                    throw new TelegramException(TelegramException.Kind.PERMANENT, 0, null,
                            "Telegram media exceeds the configured limit");
                }
                out.write(buffer, 0, read);
            }
        } catch (TelegramException e) {
            deleteQuietly(target);
            throw e;
        } catch (IOException e) {
            deleteQuietly(target);
            throw new TelegramException(TelegramException.Kind.RETRYABLE, 0, null,
                    "Telegram media download failed");
        }
        if (total == 0) {
            deleteQuietly(target);
            throw new TelegramException(TelegramException.Kind.PERMANENT, 0, null,
                    "Telegram media was empty");
        }
        return total;
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
        }
    }
    private JsonNode call(String method, Map<String, Object> body, Duration timeout) {
        String token = token();
        if (token == null || token.isBlank()) {
            throw new TelegramException(TelegramException.Kind.PERMANENT, 0, null,
                    "Telegram is not configured");
        }
        URI uri = URI.create(apiBaseUrl + "/bot" + token + "/" + method);
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body),
                        StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TelegramException(TelegramException.Kind.RETRYABLE, 0, null,
                    "Telegram request interrupted");
        } catch (IOException | RuntimeException e) {
            // Only the exception class chain is safe: messages can echo the URI.
            LOG.warn("Telegram {} transport failed at send: {}", method, exceptionClassChain(e));
            throw new TelegramException(TelegramException.Kind.RETRYABLE, 0, null,
                    "Telegram request failed");
        }
        LOG.debug("Telegram {} returned HTTP {}", method, response.statusCode());

        JsonNode root = null;
        try {
            root = JSON.readTree(response.body() == null ? "" : response.body());
        } catch (RuntimeException ignored) {
            // A malformed error body is handled as a safe typed failure below.
        }
        boolean ok = root != null && root.path("ok").asBoolean(false);
        if (!ok) {
            throw failure(response.statusCode(), root);
        }
        return root.path("result");
    }

    private TelegramException failure(int httpStatus, JsonNode root) {
        int errorCode = root == null ? httpStatus : root.path("error_code").asInt(httpStatus);
        int retryAfter = root == null ? 0 : root.path("parameters").path("retry_after").asInt(0);
        Duration retry = retryAfter > 0 ? Duration.ofSeconds(retryAfter) : null;
        if (errorCode == 429) {
            return new TelegramException(TelegramException.Kind.RATE_LIMITED, errorCode, retry,
                    "Telegram rate limit reached");
        }
        if (errorCode == 403) {
            return new TelegramException(TelegramException.Kind.BLOCKED, errorCode, null,
                    "Telegram user blocked the bot");
        }
        if (errorCode == 400 || errorCode == 404) {
            return new TelegramException(TelegramException.Kind.PERMANENT, errorCode, null,
                    "Telegram rejected the request (HTTP " + errorCode + ")");
        }
        return new TelegramException(TelegramException.Kind.RETRYABLE, errorCode, retry,
                "Telegram returned HTTP " + errorCode);
    }

    private TelegramUpdate parseUpdate(JsonNode node) {
        long updateId = node.path("update_id").asLong();
        TelegramUpdate.Message message = null;
        if (node.has("message") && !node.path("message").isNull()) {
            JsonNode m = node.path("message");
            JsonNode chat = m.path("chat");
            message = new TelegramUpdate.Message(
                    m.path("message_id").asLong(),
                    new TelegramUpdate.Chat(chat.path("id").asLong()),
                    m.path("text").asString(null),
                    m.path("caption").asString(null),
                    parseVoice(m.path("voice")),
                    parsePhoto(m.path("photo")));
        }
        TelegramUpdate.CallbackQuery callback = null;
        if (node.has("callback_query") && !node.path("callback_query").isNull()) {
            JsonNode c = node.path("callback_query");
            JsonNode messageNode = c.path("message");
            JsonNode chat = messageNode.path("chat");
            long chatId = chat.path("id").asLong(c.path("from").path("id").asLong());
            JsonNode from = c.path("from");
            callback = new TelegramUpdate.CallbackQuery(
                    c.path("id").asString(null),
                    new TelegramUpdate.Chat(chatId),
                    c.path("data").asString(null),
                    new TelegramUpdate.User(from.path("id").asLong(), from.path("first_name").asString(null)));
        }
        return new TelegramUpdate(updateId, message, callback);
    }

    private static TelegramUpdate.Voice parseVoice(JsonNode voice) {
        if (voice == null || voice.isMissingNode() || voice.isNull()) {
            return null;
        }
        String fileId = voice.path("file_id").asString(null);
        if (fileId == null || fileId.isBlank()) {
            return null;
        }
        return new TelegramUpdate.Voice(
                fileId,
                voice.path("file_unique_id").asString(null),
                voice.path("duration").asInt(0),
                voice.path("mime_type").asString(null),
                nullableLong(voice.path("file_size")));
    }

    private static TelegramUpdate.PhotoSize parsePhoto(JsonNode photo) {
        if (photo == null || !photo.isArray() || photo.size() == 0) {
            return null;
        }
        TelegramUpdate.PhotoSize largest = null;
        long largestPixels = -1;
        for (JsonNode size : photo) {
            String fileId = size.path("file_id").asString(null);
            if (fileId == null || fileId.isBlank()) {
                continue;
            }
            int width = size.path("width").asInt(0);
            int height = size.path("height").asInt(0);
            long pixels = (long) width * height;
            if (largest == null || pixels > largestPixels) {
                largest = new TelegramUpdate.PhotoSize(
                        fileId,
                        size.path("file_unique_id").asString(null),
                        width, height, nullableLong(size.path("file_size")));
                largestPixels = pixels;
            }
        }
        return largest;
    }

    private static Long nullableLong(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        long value = node.asLong(0);
        return value > 0 ? value : null;
    }

    static int requestTimeoutSeconds(int pollTimeoutSeconds) {
        return pollTimeoutSeconds + REQUEST_TIMEOUT_MARGIN_SECONDS;
    }

    private static String exceptionClassChain(Throwable error) {
        StringBuilder chain = new StringBuilder();
        Throwable current = error;
        for (int depth = 0; current != null && depth < 5; depth++) {
            if (depth > 0) {
                chain.append(" <- ");
            }
            chain.append(current.getClass().getName());
            current = current.getCause();
        }
        return chain.toString();
    }

    private String token() {
        if (fixedToken != null) {
            return fixedToken;
        }
        String envVar = properties.getTelegramTokenEnvVar();
        return envVar == null ? null : System.getenv(envVar);
    }

    private static String stripTrailingSlash(String value) {
        String result = value == null ? "" : value.trim();
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }
}
