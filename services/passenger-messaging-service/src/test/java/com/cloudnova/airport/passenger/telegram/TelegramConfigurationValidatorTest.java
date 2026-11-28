package com.cloudnova.airport.passenger.telegram;

import com.cloudnova.airport.passenger.config.AppProperties;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TelegramConfigurationValidatorTest {

    private final AppProperties properties = new AppProperties();
    private final TelegramGateway gateway = mock(TelegramGateway.class);
    private final TelegramConfigurationValidator validator =
            new TelegramConfigurationValidator(properties, gateway);

    @Test
    void disabledDoesNotRequireToken() {
        when(gateway.isConfigured()).thenReturn(false);

        assertDoesNotThrow(validator::validate);
    }

    @Test
    void enabledRequiresToken() {
        enabled();
        when(gateway.isConfigured()).thenReturn(false);

        assertThatThrownBy(validator::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TELEGRAM_BOT_TOKEN");
    }

    @Test
    void enabledWithValidConfigurationPasses() {
        enabled();
        when(gateway.isConfigured()).thenReturn(true);

        assertDoesNotThrow(validator::validate);
    }

    @Test
    void rejectsMissingTrustedTenantOrProvider() {
        enabled();
        when(gateway.isConfigured()).thenReturn(true);
        properties.getTelegram().setTenantId(" ");

        assertThatThrownBy(validator::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("tenant-id/provider-id");
    }

    @Test
    void rejectsNonPositivePollTimeout() {
        enabled();
        when(gateway.isConfigured()).thenReturn(true);
        properties.getTelegram().setPollTimeoutSeconds(0);

        assertThatThrownBy(validator::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("pollTimeoutSeconds");
    }

    @Test
    void rejectsNonPositivePollInterval() {
        enabled();
        when(gateway.isConfigured()).thenReturn(true);
        properties.getTelegram().setPollIntervalMs(0);

        assertThatThrownBy(validator::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("pollIntervalMs");
    }

    @Test
    void rejectsLeaseThatDoesNotOutlastLongPoll() {
        enabled();
        when(gateway.isConfigured()).thenReturn(true);
        properties.getTelegram().setPollTimeoutSeconds(60);
        properties.getTelegram().setLeaseSeconds(60);

        assertThatThrownBy(validator::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("leaseSeconds");
    }

    @Test
    void rejectsInvalidBaseUrlWithoutEchoingIt() {
        enabled();
        when(gateway.isConfigured()).thenReturn(true);
        properties.getTelegram().setApiBaseUrl("not-a-url");

        assertThatThrownBy(validator::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("API base URL")
                .hasMessageNotContaining("not-a-url");
    }

    private void enabled() {
        properties.getTelegram().setEnabled(true);
    }
}
