package com.cloudnova.airport.flight.repo;

import com.cloudnova.airport.flight.domain.TrackingJobEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TrackingJobRepository extends JpaRepository<TrackingJobEntity, UUID> {

    Optional<TrackingJobEntity> findByOccurrenceId(UUID occurrenceId);

    /**
     * Lease acquisition candidate selection: FOR UPDATE SKIP LOCKED guarantees
     * two workers never block each other or claim the same rows atomically.
     */
    @Query(value = """
            select id from flight.tracking_job
            where next_poll_at <= :now
              and (lease_expires_at is null or lease_expires_at < :now)
            order by next_poll_at
            limit :limit
            for update skip locked
            """, nativeQuery = true)
    List<UUID> lockDueJobIds(@Param("now") Instant now, @Param("limit") int limit);

    /** Only overwrites the lease when it is still free/expired at UPDATE time. */
    @Modifying
    @Query("""
            update TrackingJobEntity j
            set j.leaseOwner = :owner,
                j.leaseExpiresAt = :expiresAt,
                j.updatedAt = :now
            where j.id in :ids
              and (j.leaseExpiresAt is null or j.leaseExpiresAt < :now)
            """)
    int acquireLeases(@Param("ids") List<UUID> ids,
                      @Param("owner") String owner,
                      @Param("expiresAt") Instant expiresAt,
                      @Param("now") Instant now);

    @Modifying
    @Query("""
            update TrackingJobEntity j
            set j.leaseExpiresAt = :expiresAt, j.updatedAt = :now
            where j.id = :id and j.leaseOwner = :owner
              and (j.leaseExpiresAt is null or j.leaseExpiresAt > :now)
            """)
    int renewLease(@Param("id") UUID id,
                   @Param("owner") String owner,
                   @Param("expiresAt") Instant expiresAt,
                   @Param("now") Instant now);

    @Modifying
    @Query("""
            update TrackingJobEntity j
            set j.leaseOwner = null, j.leaseExpiresAt = null, j.updatedAt = :now
            where j.id in :ids and j.leaseOwner = :owner
            """)
    int releaseLeases(@Param("ids") List<UUID> ids, @Param("owner") String owner, @Param("now") Instant now);

    @Modifying
    @Query("""
            update TrackingJobEntity j
            set j.leaseOwner = null, j.leaseExpiresAt = null, j.updatedAt = :now
            where j.leaseExpiresAt < :now
            """)
    int clearExpiredLeases(@Param("now") Instant now);

    List<TrackingJobEntity> findByIdInAndLeaseOwner(List<UUID> ids, String owner);
}
