package io.github.klaillton.starter.config;

import io.github.klaillton.core.intake.IdempotencyStore;
import io.github.klaillton.core.intake.WebhookHandler;
import io.github.klaillton.starter.cleanup.ExpiredRowCleanupJob;
import io.github.klaillton.starter.cleanup.ExpiredRowCleanupScheduler;
import io.github.klaillton.starter.http.WebhookController;
import io.github.klaillton.starter.http.WebhookIntakeService;
import io.github.klaillton.starter.http.WebhookMetrics;
import io.github.klaillton.starter.store.PostgresIdempotencyStore;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;

@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnClass(JdbcTemplate.class)
@EnableConfigurationProperties(WebhookIdempotencyProperties.class)
public class WebhookIdempotencyAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    @ConditionalOnMissingBean
    IdempotencyStore idempotencyStore(JdbcTemplate jdbcTemplate) {
        return new PostgresIdempotencyStore(jdbcTemplate);
    }

    @Bean
    @ConditionalOnMissingBean
    WebhookIntakeService webhookIntakeService(
            IdempotencyStore store, Clock clock, WebhookHandler handler, WebhookIdempotencyProperties properties) {
        properties.check(clock.instant());
        return new WebhookIntakeService(store, clock, handler);
    }

    @Bean
    @ConditionalOnMissingBean
    WebhookController webhookController(
            WebhookIntakeService intake,
            WebhookIdempotencyProperties properties,
            ObjectProvider<MeterRegistry> meters) {
        return new WebhookController(intake, properties, new WebhookMetrics(meters.getIfAvailable()));
    }

    @Bean
    @ConditionalOnMissingBean
    ExpiredRowCleanupJob expiredRowCleanupJob(IdempotencyStore store, Clock clock) {
        return new ExpiredRowCleanupJob(store, clock);
    }

    @Bean
    @ConditionalOnMissingBean
    ExpiredRowCleanupScheduler expiredRowCleanupScheduler(ExpiredRowCleanupJob job) {
        return new ExpiredRowCleanupScheduler(job);
    }
}
