package com.cloudnova.airport.flight.provider;

import com.cloudnova.airport.contracts.flight.AirportFlightProvider;
import com.cloudnova.airport.contracts.flight.AirportFlightProvider.HttpRequest;
import com.cloudnova.airport.contracts.flight.AirportFlightProvider.HttpResponse;
import com.cloudnova.airport.contracts.flight.CanonicalFlightOccurrence;
import com.cloudnova.airport.contracts.flight.FlightDirection;
import com.cloudnova.airport.contracts.flight.FlightQuery;
import com.cloudnova.airport.contracts.flight.FlightQueryPage;
import com.cloudnova.airport.contracts.flight.NormalisationResult;
import com.cloudnova.airport.contracts.flight.ProviderCapabilities;
import com.cloudnova.airport.contracts.flight.SnapshotType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Schiphol Public Flight API v4 connector.
 *
 * <p>Verified against the official documentation on 2026-11-16:
 * <ul>
 *   <li>base URL {@code https://api.schiphol.nl/public/public-flights/v4}</li>
 *   <li>OAuth 2.0 client-credentials token at {@code https://api.auth.schiphol.nl/oauth/token},
 *       audience {@code https://api.schiphol.nl/public}, tokens valid 30 minutes</li>
 *   <li>{@code GET /flights} with {@code scheduleDate}, {@code flightDirection},
 *       {@code flightName}, {@code page} (0-499), 20 results per page and a
 *       {@code Link} header with {@code rel="next"}</li>
 *   <li>{@code GET /flights/{id}} for single-flight polling</li>
 *   <li>public tier rate limit 100 requests/minute, HTTP 429 with Retry-After</li>
 * </ul>
 *
 * <p>Schiphol-specific DTO parsing, status vocabulary and timestamp formats
 * live in {@link SchipholFlightMapper}; this class only handles transport,
 * token caching and pagination. Secrets are read from the environment by the
 * registry and never logged or included in exception messages.</p>
 */
public class SchipholFlightProvider implements AirportFlightProvider {

    static final String PROVIDER_ID = "schiphol";
    static final String DEFAULT_BASE_URL = "https://api.schiphol.nl/public/public-flights/v4";
    static final String DEFAULT_TOKEN_URL = "https://api.auth.schiphol.nl/oauth/token";
    static final String DEFAULT_AUDIENCE = "https://api.schiphol.nl/public";

    private static final Logger LOG = LoggerFactory.getLogger(SchipholFlightProvider.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** Refresh this long before the token expires, as recommended by Schiphol. */
    private static final Duration REFRESH_SKEW = Duration.ofSeconds(60);
    private static final Duration MIN_TOKEN_LIFETIME = Duration.ofSeconds(5);
    private static final Duration RETRY_DELAY = Duration.ofMillis(200);
    private static final int MAX_PAGE = 499;
    private static final Pattern PAGE_PARAM = Pattern.compile("[?&]page=(\\d+)");
    private static final Pattern FLIGHT_NAME = Pattern.compile("[A-Z0-9]{2,3}\\d{1,4}[A-Z]?");

    private final String tenantId;
    private final String baseUrl;
    private final String tokenUrl;
    private final String audience;
    private final String clientId;
    private final String clientSecret;
    private final AirportFlightProvider.HttpTransport transport;
    private final Clock clock;
    private final Sleeper sleeper;
    private final Object tokenLock = new Object();

    private volatile Token cachedToken;

    public SchipholFlightProvider(String tenantId, String baseUrl, String tokenUrl, String audience,
                                  String clientId, String clientSecret,
                                  AirportFlightProvider.HttpTransport transport, Clock clock) {
        this(tenantId, baseUrl, tokenUrl, audience, clientId, clientSecret, transport, clock,
                duration -> {
                    try {
                        Thread.sleep(duration.toMillis());
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new ProviderUnavailableException("Interrupted while backing off", e);
                    }
                });
    }

    SchipholFlightProvider(String tenantId, String baseUrl, String tokenUrl, String audience,
                           String clientId, String clientSecret,
                           AirportFlightProvider.HttpTransport transport, Clock clock,
                           Sleeper sleeper) {
        this.tenantId = tenantId;
        this.baseUrl = stripTrailingSlash(baseUrl);
        this.tokenUrl = tokenUrl;
        this.audience = audience;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.transport = transport;
        this.clock = clock;
        this.sleeper = sleeper;
    }

    @FunctionalInterface
    interface Sleeper {
        void sleep(Duration duration);
    }

    private record Token(String value, Instant refreshAt) {
    }

    @Override
    public String id() {
        return PROVIDER_ID;
    }

    @Override
    public String tenantId() {
        return tenantId;
    }

    @Override
    public ProviderCapabilities capabilities() {
        return new ProviderCapabilities(
                true,
                true,
                true,
                false,
                false,
                true,
                60,
                Set.of("operatingFlightNumber", "direction", "times", "status", "terminal",
                        "gate", "origin", "destination", "codeshares", "baggageBelt"));
    }

    @Override
    public void initialise() {
        requireNonBlank("tenantId", tenantId);
        requireNonBlank("baseUrl", baseUrl);
        requireNonBlank("tokenUrl", tokenUrl);
        requireNonBlank("audience", audience);
        requireNonBlank("clientId", clientId);
        requireNonBlank("clientSecret", clientSecret);
        requireHttps("baseUrl", baseUrl);
        requireHttps("tokenUrl", tokenUrl);
    }

    @Override
    public FlightQueryPage queryOccurrences(FlightQuery query) {
        if (!tenantId.equals(query.tenantId())) {
            throw new ProviderException("Schiphol provider is configured for tenant '" + tenantId + "'");
        }
        int page = pageNumber(query.cursor());
        if (page < 0 || page > MAX_PAGE) {
            return new FlightQueryPage(List.of(), null, false, SnapshotType.FULL);
        }
        HttpResponse response = authenticatedGet(flightsUrl(query, page));
        if (response.statusCode() == 204) {
            return new FlightQueryPage(List.of(), null, false, SnapshotType.FULL);
        }
        if (response.statusCode() == 404) {
            throw new ProviderException("Schiphol flight listing endpoint returned HTTP 404");
        }
        JsonNode root = parseBody(response);
        JsonNode flights = root.path("flights");
        if (!flights.isArray()) {
            throw new ProviderException("Schiphol response has no flights array");
        }
        Instant retrievedAt = clock.instant();
        List<NormalisationResult> items = new ArrayList<>();
        for (JsonNode flight : flights) {
            items.add(SchipholFlightMapper.map(flight, tenantId, retrievedAt));
        }
        String next = nextPage(response, page, flights.size());
        return new FlightQueryPage(items, next, false, SnapshotType.FULL);
    }

    @Override
    public Optional<CanonicalFlightOccurrence> findByProviderFlightId(
            String requestTenantId, String providerFlightId, FlightDirection direction) {
        if (!tenantId.equals(requestTenantId)) {
            throw new ProviderException("Schiphol provider is configured for tenant '" + tenantId + "'");
        }
        if (providerFlightId == null || !providerFlightId.matches("[0-9]+")) {
            throw new ProviderException("Schiphol flight id must be numeric");
        }
        HttpResponse response = authenticatedGet(baseUrl + "/flights/" + providerFlightId);
        if (response.statusCode() == 204 || response.statusCode() == 404) {
            return Optional.empty();
        }
        JsonNode root = parseBody(response);
        NormalisationResult result = SchipholFlightMapper.map(root, tenantId, clock.instant());
        if (result.occurrence() == null) {
            return Optional.empty();
        }
        if (result.occurrence().direction() != direction) {
            LOG.warn("Schiphol flight {} changed direction from {} to {}", providerFlightId,
                    direction, result.occurrence().direction());
        }
        return Optional.of(result.occurrence());
    }

    private String flightsUrl(FlightQuery query, int page) {
        StringBuilder url = new StringBuilder(baseUrl)
                .append("/flights?scheduleDate=").append(encode(query.localDate()))
                .append("&flightDirection=")
                .append(query.direction() == FlightDirection.ARRIVAL ? "A" : "D")
                .append("&page=").append(page)
                .append("&sort=").append(encode("+scheduleTime"));
        String flightName = normaliseFlightName(query.operatingFlightNumber());
        if (flightName != null) {
            url.append("&flightName=").append(encode(flightName));
        }
        if (query.originIata() != null && query.destinationIata() != null) {
            url.append("&route=").append(encode(query.originIata() + "-" + query.destinationIata()));
        }
        return url.toString();
    }

    /**
     * The API returns at most 20 flights and advertises the next page through
     * {@code Link: <...?page=1>; rel="next"}. When the header is absent there
     * is no next page; we never guess by record count alone.
     */
    private String nextPage(HttpResponse response, int currentPage, int recordCount) {
        Optional<String> link = response.header("Link");
        if (link.isEmpty()) {
            return null;
        }
        for (String part : link.get().split(",")) {
            if (!isNextLink(part)) {
                continue;
            }
            Matcher matcher = PAGE_PARAM.matcher(part);
            if (matcher.find()) {
                int next = Integer.parseInt(matcher.group(1));
                if (next > currentPage && next <= MAX_PAGE) {
                    return String.valueOf(next);
                }
            }
            if (currentPage < MAX_PAGE) {
                return String.valueOf(currentPage + 1);
            }
        }
        return null;
    }

    private boolean isNextLink(String part) {
        String lower = part.toLowerCase(Locale.ROOT).replace(" ", "");
        return lower.contains("rel=\"next\"") || lower.contains("rel=next");
    }

    private int pageNumber(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return 0;
        }
        try {
            return Integer.parseInt(cursor.trim());
        } catch (NumberFormatException e) {
            throw new ProviderException("Invalid Schiphol page cursor");
        }
    }

    private HttpResponse authenticatedGet(String url) {
        return get(url, false, 0);
    }

    private HttpResponse get(String url, boolean forceToken, int attempt) {
        String token = accessToken(forceToken);
        HttpResponse response;
        try {
            response = transport.send(new HttpRequest("GET", url, Map.of(
                    "Authorization", "Bearer " + token,
                    "Accept", "application/json"), null));
        } catch (ProviderUnavailableException e) {
            if (attempt == 0) {
                sleepRetry();
                return get(url, forceToken, 1);
            }
            throw e;
        }

        int status = response.statusCode();
        if (status == 401 && attempt == 0) {
            // Expired/revoked token: refresh once, then retry once. Invalid
            // credentials are NOT retried (token fetch throws).
            invalidate(token);
            return get(url, true, 1);
        }
        if ((status == 500 || status == 502 || status == 503 || status == 504) && attempt == 0) {
            sleepRetry();
            return get(url, forceToken, 1);
        }
        if (status == 429) {
            throw new ProviderQuotaException("Schiphol rate limit exceeded", retryAfter(response));
        }
        if (status == 401 || status == 403) {
            throw new ProviderAuthException("Schiphol rejected the credentials or subscription (HTTP "
                    + status + ")");
        }
        if (status >= 500 || status == 0) {
            throw new ProviderUnavailableException("Schiphol returned HTTP " + status);
        }
        if (status >= 400 && status != 404) {
            throw new ProviderException("Schiphol returned HTTP " + status);
        }
        return response;
    }

    private String accessToken(boolean forceRefresh) {
        Token current = cachedToken;
        if (!forceRefresh && isValid(current)) {
            return current.value();
        }
        synchronized (tokenLock) {
            current = cachedToken;
            if (!forceRefresh && isValid(current)) {
                return current.value();
            }
            cachedToken = requestToken(0);
            return cachedToken.value();
        }
    }

    private boolean isValid(Token token) {
        return token != null && clock.instant().isBefore(token.refreshAt());
    }

    private void invalidate(String usedToken) {
        synchronized (tokenLock) {
            if (cachedToken != null && cachedToken.value().equals(usedToken)) {
                cachedToken = null;
            }
        }
    }

    private Token requestToken(int attempt) {
        String form = "grant_type=client_credentials"
                + "&client_id=" + encode(clientId)
                + "&client_secret=" + encode(clientSecret)
                + "&audience=" + encode(audience);
        HttpResponse response;
        try {
            response = transport.send(new HttpRequest("POST", tokenUrl, Map.of(
                    "Content-Type", "application/x-www-form-urlencoded",
                    "Accept", "application/json"),
                    form.getBytes(StandardCharsets.UTF_8)));
        } catch (ProviderUnavailableException e) {
            if (attempt == 0) {
                sleepRetry();
                return requestToken(1);
            }
            throw e;
        }

        int status = response.statusCode();
        if (status == 429) {
            throw new ProviderQuotaException("Schiphol token endpoint rate limit exceeded",
                    retryAfter(response));
        }
        if (status == 400 || status == 401 || status == 403) {
            throw new ProviderAuthException("Schiphol rejected the OAuth client credentials");
        }
        if (status >= 500 || status == 0) {
            if (attempt == 0) {
                sleepRetry();
                return requestToken(1);
            }
            throw new ProviderUnavailableException("Schiphol token endpoint returned HTTP " + status);
        }
        if (status != 200) {
            throw new ProviderException("Schiphol token endpoint returned HTTP " + status);
        }

        JsonNode root = parseBody(response);
        String token = root.path("access_token").asString(null);
        if (token == null || token.isBlank()) {
            throw new ProviderAuthException("Schiphol token response has no access_token");
        }
        long expiresIn = root.path("expires_in").asLong(1800);
        Duration lifetime = Duration.ofSeconds(Math.max(expiresIn, 1));
        Duration refreshIn = lifetime.minus(REFRESH_SKEW);
        if (refreshIn.compareTo(MIN_TOKEN_LIFETIME) < 0) {
            refreshIn = lifetime.dividedBy(2);
        }
        if (refreshIn.compareTo(MIN_TOKEN_LIFETIME) < 0) {
            refreshIn = MIN_TOKEN_LIFETIME;
        }
        LOG.debug("Obtained Schiphol access token, refreshing in {}s", refreshIn.toSeconds());
        return new Token(token, clock.instant().plus(refreshIn));
    }

    private JsonNode parseBody(HttpResponse response) {
        if (response.body() == null || response.body().length == 0) {
            throw new ProviderException("Schiphol returned an empty body");
        }
        try {
            return JSON.readTree(new String(response.body(), StandardCharsets.UTF_8));
        } catch (RuntimeException e) {
            // Do not echo the body: it may contain request details.
            throw new ProviderException("Schiphol returned an unparsable JSON body");
        }
    }

    private Duration retryAfter(HttpResponse response) {
        Optional<String> header = response.header("Retry-After");
        if (header.isEmpty()) {
            return Duration.ofSeconds(60);
        }
        String value = header.get().trim();
        try {
            return Duration.ofSeconds(Math.max(1, Long.parseLong(value)));
        } catch (NumberFormatException ignored) {
            // HTTP-date form
        }
        try {
            Instant when = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
            Duration wait = Duration.between(clock.instant(), when);
            return wait.isNegative() || wait.isZero() ? Duration.ofSeconds(1) : wait;
        } catch (DateTimeParseException e) {
            return Duration.ofSeconds(60);
        }
    }

    private void sleepRetry() {
        try {
            sleeper.sleep(RETRY_DELAY);
        } catch (RuntimeException e) {
            Thread.currentThread().interrupt();
            throw new ProviderUnavailableException("Interrupted while backing off", e);
        }
    }

    private static String normaliseFlightName(String raw) {
        if (raw == null) {
            return null;
        }
        String name = raw.replace(" ", "").toUpperCase(Locale.ROOT);
        return FLIGHT_NAME.matcher(name).matches() ? name : null;
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String stripTrailingSlash(String value) {
        String result = value == null ? "" : value.trim();
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }

    private static void requireNonBlank(String name, String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Schiphol connector needs " + name);
        }
    }

    private static void requireHttps(String name, String value) {
        try {
            URI uri = URI.create(value);
            if (!"https".equals(uri.getScheme()) || uri.getHost() == null) {
                throw new IllegalStateException("Schiphol " + name + " must be an https URL");
            }
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("Schiphol " + name + " is not a valid URL");
        }
    }
}
