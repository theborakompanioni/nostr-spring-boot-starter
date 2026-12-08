package org.tbk.nostr.example.relay.impl.purge;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import org.tbk.nostr.example.relay.NostrRelayExampleApplicationProperties;
import org.tbk.nostr.example.relay.domain.event.EventEntityService;

import java.time.Clock;

@EnableScheduling
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(value = "org.tbk.nostr.example.relay.purge.enabled", havingValue = "true", matchIfMissing = true)
class EventPurgeConfig {

    @Bean
    EventPurgeJob eventPurgeJob(EventEntityService eventEntityService, NostrRelayExampleApplicationProperties properties) {
        NostrRelayExampleApplicationProperties.PurgeProperties purge = properties.getPurge();
        return new EventPurgeJob(eventEntityService, purge.getRetention(), purge.getBatchSize(), Clock.systemUTC());
    }

    @Bean
    SchedulingConfigurer eventPurgeJobSchedulingConfigurer(EventPurgeJob eventPurgeJob, NostrRelayExampleApplicationProperties properties) {
        return (ScheduledTaskRegistrar registrar) -> registrar.addFixedDelayTask(new FixedDelayTask(
                eventPurgeJob,
                properties.getPurge().getInterval(),
                properties.getPurge().getInterval()
        ));
    }
}
