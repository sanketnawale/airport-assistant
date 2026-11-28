package com.cloudnova.airport.passenger.telegram;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.cloudnova.airport.passenger.config.AppProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class TelegramPollingWorkerTest {

    private static final int BATCH_LIMIT = 50;

    private final AppProperties properties = new AppProperties();
    private final TelegramGateway gateway = mock(TelegramGateway.class);
    private final TelegramUpdateHandler handler = mock(TelegramUpdateHandler.class);
    private final TelegramStateStore state = mock(TelegramStateStore.class);
    private final TelegramPollingWorker worker =
            new TelegramPollingWorker(gateway, handler, state, properties);
    private final Logger workerLogger = (Logger) LoggerFactory.getLogger(TelegramPollingWorker.class);
    private final ListAppender<ILoggingEvent> workerLogs = new ListAppender<>();

    @BeforeEach
    void attachLogs() {
        workerLogs.start();
        workerLogger.addAppender(workerLogs);
    }

    @AfterEach
    void detachLogs() {
        workerLogger.detachAppender(workerLogs);
        workerLogs.stop();
    }

    @Test
    void disabledWorkerDoesNothing() {
        properties.getTelegram().setEnabled(false);

        worker.poll();

        verifyNoInteractions(gateway, handler, state);
    }

    @Test
    void disabledWorkerLogsThatPollingIsOff() {
        properties.getTelegram().setEnabled(false);

        worker.logStartup();

        assertThat(logged()).contains("Telegram polling worker disabled: app.telegram.enabled=false");
    }

    @Test
    void enabledWorkerLogsTimeoutsAtStartup() {
        enabled(10);
        when(gateway.isConfigured()).thenReturn(true);

        worker.logStartup();

        assertThat(logged())
                .contains("Telegram polling worker started")
                .contains("pollTimeoutSeconds=10")
                .contains("requestTimeoutSeconds=25");
    }

    @Test
    void enabledWorkerWithoutTokenDoesNotPoll() {
        enabled(10);
        when(gateway.isConfigured()).thenReturn(false);

        worker.poll();

        verifyNoInteractions(state, handler);
        verify(gateway, never()).getUpdates(anyLong(), anyInt(), anyInt());
    }

    @Test
    void enabledWorkerPollsWithConfiguredTimeout() {
        enabled(10);
        when(gateway.isConfigured()).thenReturn(true);
        when(state.acquireLease(eq("cloudnova-airport-bot"), anyString(), eq(60)))
                .thenReturn(Optional.of(5L));
        when(gateway.getUpdates(5L, 10, BATCH_LIMIT)).thenReturn(List.of());

        worker.poll();

        verify(gateway).getUpdates(5L, 10, BATCH_LIMIT);
        verifyNoInteractions(handler);
    }

    @Test
    void enabledWorkerDoesNotPollWhenLeaseIsHeldByAnotherConsumer() {
        enabled(10);
        when(gateway.isConfigured()).thenReturn(true);
        when(state.acquireLease(eq("cloudnova-airport-bot"), anyString(), eq(60)))
                .thenReturn(Optional.empty());

        worker.poll();

        verify(gateway, never()).getUpdates(anyLong(), anyInt(), anyInt());
        verifyNoInteractions(handler);
    }

    private void enabled(int pollTimeoutSeconds) {
        properties.getTelegram().setEnabled(true);
        properties.getTelegram().setPollTimeoutSeconds(pollTimeoutSeconds);
    }

    private String logged() {
        return workerLogs.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .collect(Collectors.joining("\n"));
    }
}
