package com.cloudnova.airport.passenger.media;

import com.cloudnova.airport.passenger.config.AppProperties;
import com.cloudnova.airport.passenger.domain.MediaJobEntity;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Path;

@Component
public class MediaProcessingClient {

    public enum Status { OK, NO_SPEECH, UNREADABLE, RETRYABLE, PERMANENT }

    public record Result(Status status, String text, String errorCode) {
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final RestClient rest;
    private final String token;
    private final boolean configured;

    @Autowired
    public MediaProcessingClient(AppProperties properties) {
        this(properties, System.getenv(properties.getMedia().getTokenEnvVar()));
    }

    MediaProcessingClient(AppProperties properties, String token) {
        AppProperties.Media media = properties.getMedia();
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(media.getConnectTimeoutSeconds() * 1000);
        factory.setReadTimeout(media.getProcessingTimeoutSeconds() * 1000);
        String baseUrl = stripTrailingSlash(media.getProcessingServiceUrl());
        this.rest = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
        this.token = token == null ? "" : token;
        this.configured = !baseUrl.isBlank() && !this.token.isBlank();
    }

    public boolean isConfigured() {
        return configured;
    }

    public Result process(Path file, MediaJobEntity.Kind kind) {
        if (!configured) {
            return new Result(Status.PERMANENT, null, "media_service_unconfigured");
        }
        MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
        form.add("kind", kind.name().toLowerCase(java.util.Locale.ROOT));
        form.add("file", new FileSystemResource(file));
        try {
            String body = rest.post()
                    .uri("/v1/process")
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .header("X-Media-Token", token)
                    .body(form)
                    .retrieve()
                    .body(String.class);
            return parse(body);
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            if (status == 400 || status == 413 || status == 415 || status == 422) {
                return new Result(Status.PERMANENT, null, "invalid_media");
            }
            if (status == 401 || status == 403) {
                return new Result(Status.PERMANENT, null, "media_auth_failed");
            }
            return new Result(Status.RETRYABLE, null, "media_http_" + status);
        } catch (RestClientException e) {
            return new Result(Status.RETRYABLE, null, "media_unreachable");
        }
    }

    private Result parse(String body) {
        if (body == null || body.isBlank()) {
            return new Result(Status.PERMANENT, null, "media_empty_response");
        }
        try {
            JsonNode root = JSON.readTree(body);
            String status = root.path("status").asString("");
            String text = root.path("text").asString(null);
            return switch (status) {
                case "ok" -> new Result(Status.OK, text, null);
                case "no_speech" -> new Result(Status.NO_SPEECH, null, "no_speech");
                case "unreadable" -> new Result(Status.UNREADABLE, null, "unreadable");
                default -> new Result(Status.PERMANENT, null, "media_bad_response");
            };
        } catch (RuntimeException e) {
            return new Result(Status.PERMANENT, null, "media_bad_response");
        }
    }

    private static String stripTrailingSlash(String value) {
        String result = value == null ? "" : value.trim();
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }
}
