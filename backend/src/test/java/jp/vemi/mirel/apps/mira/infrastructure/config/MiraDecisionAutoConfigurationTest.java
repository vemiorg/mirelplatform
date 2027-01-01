package jp.vemi.mirel.apps.mira.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.ai.model.openai.autoconfigure.OpenAiDecisionAutoConfiguration;
import org.springframework.ai.openai.OpenAiDecisionModel;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import jp.vemi.mirel.apps.mira.domain.service.MiraSettingService;
import jp.vemi.mirel.apps.mira.domain.service.TokenQuotaService;
import jp.vemi.mirel.apps.mira.infrastructure.ai.AiProviderClient;
import jp.vemi.mirel.apps.mira.infrastructure.ai.AiProviderFactory;
import jp.vemi.mirel.apps.mira.infrastructure.ai.TokenCounter;
import jp.vemi.mirel.apps.mira.infrastructure.monitoring.MiraMetrics;

class MiraDecisionAutoConfigurationTest {

    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration(classes = OpenAiDecisionAutoConfiguration.class)
    static class DecisionConfiguration {
    }

    @Test
    void startsWithoutUnusedDecisionCredentialsAndRetainsManualMiraProvider() {
        MiraAiProperties properties = new MiraAiProperties();
        properties.setProvider(MiraAiProperties.PROVIDER_VERTEX_AI_GEMINI);
        AiProviderClient manualProvider = mock(AiProviderClient.class);
        when(manualProvider.getProviderName()).thenReturn(MiraAiProperties.PROVIDER_VERTEX_AI_GEMINI);
        when(manualProvider.isAvailable()).thenReturn(true);

        AiProviderFactory factory = new AiProviderFactory(
                List.of(manualProvider), properties, mock(MiraSettingService.class),
                mock(MiraMetrics.class), mock(TokenQuotaService.class), mock(TokenCounter.class));

        // Import the real dependency auto-configuration, and load the actual Mirel
        // application configuration rather than duplicating its exclusion list here.
        new ApplicationContextRunner()
                .withPropertyValues(
                        "spring.config.location=classpath:/config/application.yml",
                        "spring.profiles.active=prod",
                        "spring.ai.openai.api-key=",
                        "spring.ai.openai.decision.api-key=")
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withUserConfiguration(DecisionConfiguration.class)
                .withBean(AiProviderFactory.class, () -> factory)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(OpenAiDecisionModel.class);
                    assertThat(context.getBean(AiProviderFactory.class).getProvider()).isSameAs(manualProvider);
                });
    }
}
