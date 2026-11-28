package com.cloudnova.airport.passenger.telegram;

import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

/**
 * Durable long-polling state:
 * - a database lease makes exactly one consumer active per bot,
 * - the offset survives restarts,
 * - each update id is recorded at most once (Telegram may redeliver).
 */
@Repository
public class TelegramStateStore {

    private final NamedParameterJdbcTemplate jdbc;

    public TelegramStateStore(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Takes or renews the lease. Returns the persisted offset when this
     * process owns the bot, empty when another consumer holds an unexpired
     * lease.
     */
    @Transactional
    public Optional<Long> acquireLease(String botKey, String owner, int leaseSeconds) {
        String sql = """
                insert into passengers.telegram_poll_state
                    (bot_key, next_update_id, lease_owner, lease_until, updated_at)
                values (:botKey, 0, :owner, now() + (:leaseSeconds * interval '1 second'), now())
                on conflict (bot_key) do update
                    set lease_owner = excluded.lease_owner,
                        lease_until = excluded.lease_until,
                        updated_at = now()
                    where passengers.telegram_poll_state.lease_until is null
                       or passengers.telegram_poll_state.lease_until < now()
                       or passengers.telegram_poll_state.lease_owner = excluded.lease_owner
                returning next_update_id
                """;
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("botKey", botKey)
                .addValue("owner", owner)
                .addValue("leaseSeconds", leaseSeconds);
        try {
            Long offset = jdbc.queryForObject(sql, params, Long.class);
            return Optional.ofNullable(offset);
        } catch (EmptyResultDataAccessException e) {
            return Optional.empty();
        }
    }

    public Optional<Long> nextUpdateId(String botKey) {
        try {
            Long value = jdbc.queryForObject(
                    "select next_update_id from passengers.telegram_poll_state where bot_key = :botKey",
                    new MapSqlParameterSource("botKey", botKey), Long.class);
            return Optional.ofNullable(value);
        } catch (EmptyResultDataAccessException e) {
            return Optional.empty();
        }
    }

    public boolean isProcessed(long updateId) {
        Integer count = jdbc.queryForObject(
                "select count(*) from passengers.telegram_update where update_id = :id and processed_at is not null",
                new MapSqlParameterSource("id", updateId), Integer.class);
        return count != null && count > 0;
    }

    @Transactional
    public void markProcessed(long updateId, String chatId, String outcome) {
        String sql = """
                insert into passengers.telegram_update (update_id, chat_id, processed_at, outcome)
                values (:id, :chatId, now(), :outcome)
                on conflict (update_id) do update
                    set processed_at = now(), outcome = excluded.outcome
                """;
        jdbc.update(sql, new MapSqlParameterSource()
                .addValue("id", updateId)
                .addValue("chatId", chatId)
                .addValue("outcome", truncate(outcome)));
    }

    @Transactional
    public void advance(String botKey, long nextUpdateId) {
        jdbc.update("""
                update passengers.telegram_poll_state
                set next_update_id = greatest(next_update_id, :next), updated_at = now()
                where bot_key = :botKey
                """, new MapSqlParameterSource()
                .addValue("botKey", botKey)
                .addValue("next", nextUpdateId));
    }

    private String truncate(String value) {
        if (value == null) {
            return null;
        }
        return value.length() > 200 ? value.substring(0, 200) : value;
    }
}
