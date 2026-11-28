package com.cloudnova.airport.passenger.telegram;

import com.cloudnova.airport.passenger.domain.PassengerEntity;
import com.cloudnova.airport.passenger.domain.TelegramConversationEntity;
import com.cloudnova.airport.passenger.media.MediaIntakeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TelegramMediaHandlerTest {

    private final TelegramGateway gateway = mock(TelegramGateway.class);
    private final TelegramSessionService sessions = mock(TelegramSessionService.class);
    private final MediaIntakeService intake = mock(MediaIntakeService.class);
    private final TelegramMediaHandler handler = new TelegramMediaHandler(gateway, sessions, intake);

    private TelegramSessionService.Session session;
    private TelegramUpdate.Message message;

    @BeforeEach
    void setUp() {
        PassengerEntity passenger = new PassengerEntity();
        passenger.setId(UUID.randomUUID());
        TelegramConversationEntity conversation = new TelegramConversationEntity();
        conversation.setChatId("42");
        conversation.setLanguage("en");
        conversation.setVersion(3);
        session = new TelegramSessionService.Session(conversation, passenger);
        message = new TelegramUpdate.Message(7, new TelegramUpdate.Chat(42), null, null,
                new TelegramUpdate.Voice("file-1", "unique-1", 5, "audio/ogg", 500L), null);
        when(sessions.save(any(TelegramSessionService.Session.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void acceptedMediaIsAcknowledgedAfterEnqueue() {
        when(intake.validate(any(), any())).thenReturn(new MediaIntakeService.Decision(
                MediaIntakeService.Outcome.ACCEPTED, com.cloudnova.airport.passenger.domain.MediaJobEntity.Kind.VOICE,
                "file-1", "unique-1"));
        when(intake.enqueue(eq("42"), any(), eq(9L), any(), eq(3L)))
                .thenReturn(MediaIntakeService.Outcome.ACCEPTED);

        handler.handle(session, message, 9);

        verify(intake).enqueue(eq("42"), any(), eq(9L), any(), eq(3L));
        verify(gateway).sendMessage(eq("42"), any(String.class), eq(List.of()));
    }

    @Test
    void disabledOrOversizedMediaIsRejectedBeforeQueueing() {
        when(intake.validate(any(), any())).thenReturn(new MediaIntakeService.Decision(
                MediaIntakeService.Outcome.TOO_LONG, null, null, null));

        handler.handle(session, message, 10);

        verify(intake, never()).enqueue(any(), any(), anyLong(), any(), anyLong());
        verify(gateway).sendMessage(eq("42"), any(String.class), eq(List.of()));
    }

    @Test
    void cancelDelegatesToTheDurableQueue() {
        handler.cancelPending("42");
        verify(intake).cancelForChat("42");
    }
}
