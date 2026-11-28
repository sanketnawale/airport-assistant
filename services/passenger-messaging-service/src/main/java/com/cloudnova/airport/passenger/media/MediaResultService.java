package com.cloudnova.airport.passenger.media;

import com.cloudnova.airport.passenger.domain.MediaJobEntity;
import com.cloudnova.airport.passenger.repo.MediaJobRepository;
import com.cloudnova.airport.passenger.telegram.FlightDiscoveryCoordinator;
import com.cloudnova.airport.passenger.telegram.TelegramSessionService;
import org.springframework.stereotype.Service;

@Service
public class MediaResultService {

    public enum Result { COMPLETED, SUPERSEDED, RETRYABLE }

    private final TelegramSessionService sessions;
    private final FlightDiscoveryCoordinator coordinator;
    private final MediaJobRepository jobs;

    public MediaResultService(TelegramSessionService sessions,
                              FlightDiscoveryCoordinator coordinator,
                              MediaJobRepository jobs) {
        this.sessions = sessions;
        this.coordinator = coordinator;
        this.jobs = jobs;
    }

    public Result handle(MediaJobEntity job, String text) {
        TelegramSessionService.Session session = sessions.open(job.getChatId());
        if (!compatible(session, job)) {
            return Result.SUPERSEDED;
        }
        boolean active = jobs.findById(job.getId())
                .map(current -> current.getStatus() == MediaJobEntity.Status.PROCESSING)
                .orElse(false);
        if (!active) {
            return Result.SUPERSEDED;
        }
        coordinator.handleMedia(job.getChatId(), session, text);
        return Result.COMPLETED;
    }

    private boolean compatible(TelegramSessionService.Session session, MediaJobEntity job) {
        return session.passenger() != null
                && session.passenger().getId().equals(job.getPassengerId())
                && session.conversation().getVersion() == job.getConversationVersion();
    }
}
