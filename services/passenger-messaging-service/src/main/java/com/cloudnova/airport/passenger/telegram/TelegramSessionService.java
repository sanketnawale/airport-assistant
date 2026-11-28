package com.cloudnova.airport.passenger.telegram;

import com.cloudnova.airport.passenger.config.AppProperties;
import com.cloudnova.airport.passenger.domain.ChannelIdentityEntity;
import com.cloudnova.airport.passenger.domain.PassengerEntity;
import com.cloudnova.airport.passenger.domain.TelegramConversationEntity;
import com.cloudnova.airport.passenger.repo.ChannelIdentityRepository;
import com.cloudnova.airport.passenger.repo.PassengerRepository;
import com.cloudnova.airport.passenger.repo.TelegramConversationRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;

/**
 * Resolves a Telegram chat to exactly one passenger under the trusted bot
 * tenant. No tenant or airport is ever read from the chat.
 */
@Service
public class TelegramSessionService {

    private final TelegramConversationRepository conversations;
    private final ChannelIdentityRepository identities;
    private final PassengerRepository passengers;
    private final TelegramIdentityRegistrar registrar;
    private final AppProperties properties;

    public TelegramSessionService(TelegramConversationRepository conversations,
                                  ChannelIdentityRepository identities,
                                  PassengerRepository passengers,
                                  TelegramIdentityRegistrar registrar,
                                  AppProperties properties) {
        this.conversations = conversations;
        this.identities = identities;
        this.passengers = passengers;
        this.registrar = registrar;
        this.properties = properties;
    }

    public record Session(TelegramConversationEntity conversation, PassengerEntity passenger) {
        public String language() {
            return conversation.getLanguage() == null ? "en" : conversation.getLanguage();
        }
    }

    /** Opens or creates the conversation without creating a passenger. */
    @Transactional
    public Session open(String chatId) {
        TelegramConversationEntity conversation = conversations.findById(chatId).orElseGet(() -> {
            TelegramConversationEntity created = new TelegramConversationEntity();
            created.setChatId(chatId);
            created.setTenantId(properties.getTelegram().getTenantId());
            created.setLanguage("en");
            created.setState("AWAIT_START");
            return created;
        });
        Optional<ChannelIdentityEntity> identity = identities
                .findByChannelAndExternalRef(ChannelIdentityEntity.Channel.TELEGRAM, chatId);
        PassengerEntity passenger = identity
                .flatMap(i -> passengers.findById(i.getPassengerId()))
                .orElse(null);
        if (passenger != null) {
            conversation.setPassengerId(passenger.getId());
            if (conversation.getLanguage() == null || conversation.getLanguage().isBlank()) {
                conversation.setLanguage(passenger.getLanguage());
            }
        }
        return new Session(conversation, passenger);
    }

    /** /start is the only place a passenger identity is created. */
    @Transactional
    public Session start(String chatId, String displayName) {
        Session session = open(chatId);
        if (session.passenger() != null) {
            session.conversation().setState("AWAIT_LANGUAGE");
            clearPending(session.conversation());
            return new Session(save(session.conversation()), session.passenger());
        }
        PassengerEntity passenger;
        try {
            passenger = registrar.create(properties.getTelegram().getTenantId(), chatId, displayName);
        } catch (DataIntegrityViolationException race) {
            // A concurrent /start won in its own transaction; use its passenger.
            passenger = identities
                    .findByChannelAndExternalRef(ChannelIdentityEntity.Channel.TELEGRAM, chatId)
                    .flatMap(i -> passengers.findById(i.getPassengerId()))
                    .orElseThrow(() -> race);
        }

        TelegramConversationEntity conversation = session.conversation();
        conversation.setPassengerId(passenger.getId());
        conversation.setTenantId(passenger.getTenantId());
        conversation.setLanguage(passenger.getLanguage());
        conversation.setState("AWAIT_LANGUAGE");
        clearPending(conversation);
        return new Session(save(conversation), passenger);
    }

    @Transactional
    public void setLanguage(Session session, String language) {
        session.conversation().setLanguage(language);
        session.conversation().setState("AWAIT_FLIGHT");
        clearPending(session.conversation());
        if (session.passenger() != null) {
            session.passenger().setLanguage(language);
            passengers.save(session.passenger());
        }
        save(session.conversation());
    }

    @Transactional
    public TelegramConversationEntity save(TelegramConversationEntity conversation) {
        conversation.setVersion(conversation.getVersion() + 1);
        conversation.setUpdatedAt(Instant.now());
        return conversations.save(conversation);
    }

    @Transactional
    public Session save(Session session) {
        return new Session(save(session.conversation()), session.passenger());
    }

    @Transactional
    public void clearPending(Session session) {
        clearPending(session.conversation());
        save(session.conversation());
    }

    @Transactional
    public void setPendingDetails(Session session, String flightNumber, LocalDate date,
                                  String direction, String state) {
        setPendingSearch(session, flightNumber, date, null, null, direction, null, null, state);
    }

    @Transactional
    public void setPendingSearch(Session session, String flightNumber, LocalDate date,
                                 String originIata, String destinationIata,
                                 String direction, String timeWindow, String placeRole,
                                 String state) {
        TelegramConversationEntity conversation = session.conversation();
        conversation.setPendingFlightNo(flightNumber);
        conversation.setPendingDate(date);
        conversation.setPendingProvider(properties.getTelegram().getProviderId());
        conversation.setPendingDirection(direction);
        conversation.setPendingOriginIata(originIata);
        conversation.setPendingDestinationIata(destinationIata);
        conversation.setPendingTimeWindow(timeWindow);
        conversation.setPendingPlaceRole(placeRole);
        conversation.setPendingProviderFlightId(null);
        conversation.setPendingOccurrenceId(null);
        conversation.setState(state);
        save(conversation);
    }

    private void clearPending(TelegramConversationEntity conversation) {
        conversation.setPendingFlightNo(null);
        conversation.setPendingDate(null);
        conversation.setPendingProvider(null);
        conversation.setPendingDirection(null);
        conversation.setPendingProviderFlightId(null);
        conversation.setPendingOccurrenceId(null);
        conversation.setPendingOriginIata(null);
        conversation.setPendingDestinationIata(null);
        conversation.setPendingTimeWindow(null);
        conversation.setPendingPlaceRole(null);
    }
}
