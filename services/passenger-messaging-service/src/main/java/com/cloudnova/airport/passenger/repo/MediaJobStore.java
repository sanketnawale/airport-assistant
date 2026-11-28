package com.cloudnova.airport.passenger.repo;

import com.cloudnova.airport.passenger.domain.MediaJobEntity;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.Optional;
import java.util.UUID;

@Repository
public class MediaJobStore {

    private final NamedParameterJdbcTemplate jdbc;

    public MediaJobStore(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public boolean acquireWorkerLease(String owner, int seconds) {
        String sql = """
                insert into passengers.media_worker_state (id, lease_owner, lease_until)
                values ('global', :owner, now() + (:seconds * interval '1 second'))
                on conflict (id) do update
                    set lease_owner = excluded.lease_owner,
                        lease_until = excluded.lease_until
                    where passengers.media_worker_state.lease_until is null
                       or passengers.media_worker_state.lease_until < now()
                       or passengers.media_worker_state.lease_owner = excluded.lease_owner
                returning lease_owner
                """;
        try {
            String current = jdbc.queryForObject(sql, new MapSqlParameterSource()
                    .addValue("owner", owner)
                    .addValue("seconds", seconds), String.class);
            return owner.equals(current);
        } catch (EmptyResultDataAccessException e) {
            return false;
        }
    }

    @Transactional
    public void releaseWorkerLease(String owner) {
        jdbc.update("""
                update passengers.media_worker_state
                set lease_owner = null, lease_until = null
                where id = 'global' and lease_owner = :owner
                """, new MapSqlParameterSource("owner", owner));
    }

    @Transactional
    public Optional<UUID> claimNext(String owner, int leaseSeconds) {
        String sql = """
                with candidate as (
                    select id
                    from passengers.media_job
                    where status = 'QUEUED' and next_attempt_at <= now()
                    order by created_at, id
                    for update skip locked
                    limit 1
                )
                update passengers.media_job j
                set status = 'PROCESSING',
                    lease_owner = :owner,
                    lease_until = now() + (:leaseSeconds * interval '1 second'),
                    attempts = j.attempts + 1,
                    updated_at = now()
                from candidate c
                where j.id = c.id
                returning j.id
                """;
        try {
            return Optional.ofNullable(jdbc.queryForObject(sql, new MapSqlParameterSource()
                    .addValue("owner", owner)
                    .addValue("leaseSeconds", leaseSeconds), UUID.class));
        } catch (EmptyResultDataAccessException e) {
            return Optional.empty();
        }
    }

    @Transactional
    public boolean markTerminalIfOwned(UUID id, String owner, MediaJobEntity.Status status,
                                       String errorCode) {
        int updated = jdbc.update("""
                update passengers.media_job
                set status = :status,
                    error_code = :errorCode,
                    lease_owner = null,
                    lease_until = null,
                    temp_path = null,
                    updated_at = now(),
                    completed_at = now()
                where id = :id and status = 'PROCESSING' and lease_owner = :owner
                """, new MapSqlParameterSource()
                .addValue("id", id)
                .addValue("owner", owner)
                .addValue("status", status.name())
                .addValue("errorCode", errorCode));
        return updated == 1;
    }

    @Transactional
    public boolean requeueIfOwned(UUID id, String owner, Instant nextAttemptAt, String errorCode) {
        int updated = jdbc.update("""
                update passengers.media_job
                set status = 'QUEUED',
                    error_code = :errorCode,
                    lease_owner = null,
                    lease_until = null,
                    temp_path = null,
                    next_attempt_at = :nextAttemptAt,
                    updated_at = now()
                where id = :id and status = 'PROCESSING' and lease_owner = :owner
                """, new MapSqlParameterSource()
                .addValue("id", id)
                .addValue("owner", owner)
                .addValue("nextAttemptAt", Timestamp.from(nextAttemptAt))
                .addValue("errorCode", errorCode));
        return updated == 1;
    }

    @Transactional
    public void setTempPath(UUID id, String owner, String tempPath) {
        jdbc.update("""
                update passengers.media_job
                set temp_path = :tempPath, updated_at = now()
                where id = :id and status = 'PROCESSING' and lease_owner = :owner
                """, new MapSqlParameterSource()
                .addValue("id", id)
                .addValue("owner", owner)
                .addValue("tempPath", tempPath));
    }

    @Transactional
    public int cancelForChat(String chatId) {
        return jdbc.update("""
                update passengers.media_job
                set status = 'CANCELLED',
                    error_code = 'conversation_cancelled',
                    lease_owner = null,
                    lease_until = null,
                    temp_path = null,
                    updated_at = now(),
                    completed_at = now()
                where chat_id = :chatId
                  and status in ('QUEUED', 'PROCESSING')
                """, new MapSqlParameterSource("chatId", chatId));
    }

    @Transactional
    public int requeueExpiredLeases(int maxAttempts) {
        int requeued = jdbc.update("""
                update passengers.media_job
                set status = 'QUEUED',
                    error_code = 'lease_expired',
                    lease_owner = null,
                    lease_until = null,
                    next_attempt_at = now(),
                    updated_at = now()
                where status = 'PROCESSING'
                  and lease_until < now()
                  and attempts < :maxAttempts
                """, new MapSqlParameterSource("maxAttempts", maxAttempts));
        jdbc.update("""
                update passengers.media_job
                set status = 'FAILED',
                    error_code = 'lease_expired',
                    lease_owner = null,
                    lease_until = null,
                    temp_path = null,
                    updated_at = now(),
                    completed_at = now()
                where status = 'PROCESSING'
                  and lease_until < now()
                  and attempts >= :maxAttempts
                """, new MapSqlParameterSource("maxAttempts", maxAttempts));
        return requeued;
    }

    @Transactional
    public int deleteTerminalBefore(Collection<MediaJobEntity.Status> statuses, Instant before) {
        if (statuses.isEmpty()) {
            return 0;
        }
        return jdbc.update("""
                delete from passengers.media_job
                where status in (:statuses)
                  and completed_at is not null
                  and completed_at < :before
                """, new MapSqlParameterSource()
                .addValue("statuses", statuses.stream().map(Enum::name).toList())
                .addValue("before", Timestamp.from(before)));
    }
}
