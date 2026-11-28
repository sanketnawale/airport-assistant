package com.cloudnova.airport.passenger.repo;

import com.cloudnova.airport.passenger.domain.TelegramConversationEntity;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TelegramConversationRepository extends JpaRepository<TelegramConversationEntity, String> {
}
