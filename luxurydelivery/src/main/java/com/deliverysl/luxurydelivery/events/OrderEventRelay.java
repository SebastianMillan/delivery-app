package com.deliverysl.luxurydelivery.events;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;

public final class OrderEventRelay {
    private static final Logger log = LoggerFactory.getLogger(OrderEventRelay.class);

    private final OrderEventOutbox outbox;
    private final KafkaTemplate<String, String> kafka;
    private final TransactionTemplate transaction;
    private final Counter failures;

    public OrderEventRelay(OrderEventOutbox outbox, KafkaTemplate<String, String> kafka,
                           PlatformTransactionManager transactionManager, MeterRegistry metrics) {
        this.outbox = outbox;
        this.kafka = kafka;
        transaction = new TransactionTemplate(transactionManager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        failures = Counter.builder("events.outbox.publish.failures")
                .description("Failed outbox relay attempts").register(metrics);
    }

    @Scheduled(fixedDelayString = "${app.events.poll-delay-ms:250}")
    public void poll() {
        try {
            publishNext();
        } catch (RuntimeException e) {
            log.warn("Order event relay will retry after its lease expires ({})", e.getClass().getSimpleName());
        }
    }

    public boolean publishNext() {
        UUID token = UUID.randomUUID();
        try {
            return transaction.execute(status -> outbox.claim(token))
                    .map(id -> transaction.execute(status -> outbox.lockClaim(id, token).map(publication -> {
                        // The row lock prevents another worker from sending this head while the broker resolves the send.
                        kafka.send(OrderEvent.TOPIC, publication.key(), publication.envelope()).join();
                        outbox.markPublished(id);
                        return true;
                    }).orElse(false)))
                    .orElse(false);
        } catch (RuntimeException e) {
            failures.increment();
            throw e;
        }
    }
}
