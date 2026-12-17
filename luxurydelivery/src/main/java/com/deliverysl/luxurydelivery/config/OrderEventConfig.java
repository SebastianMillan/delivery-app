package com.deliverysl.luxurydelivery.config;

import com.deliverysl.luxurydelivery.events.OrderEventInbox;
import com.deliverysl.luxurydelivery.events.OrderEventJson;
import com.deliverysl.luxurydelivery.events.OrderEventOutbox;
import com.deliverysl.luxurydelivery.events.OrderEventRelay;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.boot.kafka.autoconfigure.ConcurrentKafkaListenerContainerFactoryConfigurer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.util.backoff.FixedBackOff;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;

@Configuration(proxyBeanMethods = false)
@Profile("postgres")
public class OrderEventConfig {
    @Bean
    OrderEventJson orderEventJson(JsonMapper mapper) {
        return new OrderEventJson(mapper);
    }

    @Bean
    OrderEventOutbox orderEventOutbox(JdbcClient jdbc, OrderEventJson json) {
        return new OrderEventOutbox(jdbc, json);
    }

    @Bean
    OrderEventInbox orderEventInbox(JdbcClient jdbc, OrderEventJson json) {
        return new OrderEventInbox(jdbc, json);
    }

    @Bean
    MeterBinder orderEventOutboxMetrics(JdbcClient jdbc) {
        return registry -> Gauge.builder("events.outbox.oldest.pending", jdbc, client -> client.sql("""
                    SELECT COALESCE(EXTRACT(EPOCH FROM clock_timestamp() - MIN(created_at)), 0)
                    FROM order_event_outbox WHERE published_at IS NULL
                    """).query(Double.class).single())
                .description("Age of the oldest unconfirmed order event").baseUnit("seconds").register(registry);
    }

    @Configuration(proxyBeanMethods = false)
    @Profile("postgres & events")
    @EnableScheduling
    static class Worker {
        @Bean
        OrderEventRelay orderEventRelay(OrderEventOutbox outbox, KafkaTemplate<String, String> kafka,
                                        PlatformTransactionManager transactions, MeterRegistry metrics) {
            return new OrderEventRelay(outbox, kafka, transactions, metrics);
        }

        @Bean
        ConcurrentKafkaListenerContainerFactory<Object, Object> orderEventListenerFactory(
                ConcurrentKafkaListenerContainerFactoryConfigurer configurer,
                ConsumerFactory<Object, Object> consumerFactory) {
            var factory = new ConcurrentKafkaListenerContainerFactory<Object, Object>();
            configurer.configure(factory, consumerFactory);
            factory.getContainerProperties().setAckMode(ContainerProperties.AckMode.RECORD);
            // Only the inbox decides which deliveries are permanently invalid and may be acknowledged.
            var errors = new DefaultErrorHandler(new FixedBackOff(1_000L, FixedBackOff.UNLIMITED_ATTEMPTS));
            errors.setClassifications(Map.of(), true);
            factory.setCommonErrorHandler(errors);
            return factory;
        }
    }
}
