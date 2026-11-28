package com.cloudnova.airport.passenger.repo;

import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Opaque, expiring selection tokens scoped to a passenger and conversation.
 * The payload for an OPTION is a flight view map; for a PAGE it is a route
 * query plus cursor. No passenger text, audio or chat id is stored.
 */
@Repository
public class SearchSelectionStore {

    public record Token(UUID token, String kind, String payloadJson, long version) {
    }

    private final NamedParameterJdbcTemplate jdbc;

    public SearchSelectionStore(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public UUID create(String chatId, UUID passengerId, long conversationVersion,
                       String kind, String payloadJson, Instant expiresAt) {
        UUID token = UUID.randomUUID();
        jdbc.update("""
                insert into passengers.telegram_selection
                    (token, passenger_id, chat_id, conversation_version, kind, payload, expires_at)
                values (:token, :passengerId, :chatId, :version, :kind,
                        CAST(:payload AS jsonb), :expiresAt)
                """, new MapSqlParameterSource()
                .addValue("token", token)
                .addValue("passengerId", passengerId)
                .addValue("chatId", chatId)
                .addValue("version", conversationVersion)
                .addValue("kind", kind)
                .addValue("payload", payloadJson)
                .addValue("expiresAt", expiresAt));
        return token;
    }

    public Optional<Token> find(UUID token, UUID passengerId, String chatId) {
        try {
            Token found = jdbc.queryForObject("""
                    select kind, payload::text as payload, conversation_version
                    from passengers.telegram_selection
                    where token = :token and passenger_id = :passengerId
                      and chat_id = :chatId and expires_at > now()
                    """, new MapSqlParameterSource()
                    .addValue("token", token)
                    .addValue("passengerId", passengerId)
                    .addValue("chatId", chatId), (rs, rowNum) ->
                    new Token(token, rs.getString("kind"), rs.getString("payload"),
                            rs.getLong("conversation_version")));
            return Optional.ofNullable(found);
        } catch (EmptyResultDataAccessException e) {
            return Optional.empty();
        }
    }

    public int deleteExpired() {
        return jdbc.getJdbcOperations().update(
                "delete from passengers.telegram_selection where expires_at <= now()");
    }
}
