package edu.rutmiit.demo.demorest.event;

import edu.rutmiit.demo.events.RoutingKeys;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Component
@ConditionalOnProperty(name = "app.outbox.enabled", havingValue = "true", matchIfMissing = true)
public class OutboxRelay {
    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    private final OutboxStore outbox;
    private final RabbitTemplate rabbit;
    private final MeterRegistry meters;

    public OutboxRelay(OutboxStore outbox, RabbitTemplate rabbit, MeterRegistry meters) {
        this.outbox = outbox;
        this.rabbit = rabbit;
        this.meters = meters;
    }

    @Scheduled(fixedDelayString = "${app.outbox.fixed-delay:1000}")
    public void publishBatch() {
        for (UUID id : outbox.due()) {
            outbox.reserve(id).ifPresent(this::publish);
        }
    }

    private void publish(OutboxStore.PendingEvent event) {
        try {
            var properties = new MessageProperties();
            properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
            properties.setContentEncoding(StandardCharsets.UTF_8.name());
            properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
            properties.setMessageId(event.id().toString());
            var message = new Message(event.payload().getBytes(StandardCharsets.UTF_8), properties);
            var correlation = new CorrelationData(UUID.randomUUID().toString());
            rabbit.send(RoutingKeys.EXCHANGE, event.routingKey(), message, correlation);

            var confirm = correlation.getFuture().get(5, TimeUnit.SECONDS);
            if (!confirm.ack() || correlation.getReturned() != null) {
                throw new IllegalStateException("RabbitMQ не подтвердил маршрутизированную публикацию");
            }
            outbox.markPublished(event.id());
            meters.counter("footballscore.outbox.publications", "result", "confirmed").increment();
            log.info("Outbox published: eventId={}", event.id());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Outbox relay interrupted", interrupted);
        } catch (Exception failure) {
            meters.counter("footballscore.outbox.publications", "result", "retry").increment();
            log.warn("Outbox retry: eventId={}, reason={}", event.id(), failure.toString());
        }
    }
}
