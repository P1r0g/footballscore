package edu.rutmiit.demo.auditservice;

import edu.rutmiit.demo.auditservice.config.RabbitMQConfig;
import edu.rutmiit.demo.auditservice.listener.AuditEventListener;
import edu.rutmiit.demo.events.EventEnvelope;
import edu.rutmiit.demo.events.MatchEvent;
import edu.rutmiit.demo.events.RoutingKeys;
import edu.rutmiit.demo.footballscoreapicontract.dto.MatchStatus;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.*;

@SpringBootTest(properties = "management.server.port=0")
@Testcontainers
class AuditDeliveryIntegrationTest {
    @Container static final PostgreSQLContainer DB = new PostgreSQLContainer("postgres:17-alpine");
    @Container static final RabbitMQContainer BROKER = new RabbitMQContainer("rabbitmq:4-management");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", DB::getJdbcUrl);
        r.add("spring.datasource.username", DB::getUsername);
        r.add("spring.datasource.password", DB::getPassword);
        r.add("spring.rabbitmq.host", BROKER::getHost);
        r.add("spring.rabbitmq.port", () -> BROKER.getMappedPort(5672));
        r.add("spring.rabbitmq.username", () -> "guest");
        r.add("spring.rabbitmq.password", () -> "guest");
    }

    @Autowired AuditEventListener listener;
    @Autowired JdbcTemplate jdbc;
    @Autowired RabbitTemplate rabbit;
    @Autowired JsonMapper json;
    @Autowired MeterRegistry meters;

    private EventEnvelope<MatchEvent.Created> event() {
        return EventEnvelope.wrap(new MatchEvent.Created(1L, 1L, "Home", 2L, "Away", MatchStatus.SCHEDULED),
                "demo-rest", RoutingKeys.MATCH_CREATED);
    }

    private Message message(byte[] payload) {
        var properties = new MessageProperties();
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        return new Message(payload, properties);
    }

    private int count(String table, EventEnvelope<?> event) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE event_id=?",
                Integer.class, UUID.fromString(event.metadata().eventId()));
    }

    @Test
    void duplicateDeliveriesProduceOneEffect() throws Exception {
        var event = event();
        Message message = message(json.writeValueAsBytes(event));
        var duplicates = meters.counter("footballscore.audit.events", "result", "duplicate");
        double before = duplicates.count();
        for (int i = 0; i < 3; i++) {
            rabbit.send(RoutingKeys.EXCHANGE, RoutingKeys.MATCH_CREATED, message);
        }
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (duplicates.count() < before + 2 && System.nanoTime() < deadline) {
            Thread.sleep(100);
        }
        assertThat(duplicates.count()).isGreaterThanOrEqualTo(before + 2);
        assertThat(count("audit_entries", event)).isOne();
        assertThat(count("processed_messages", event)).isOne();
    }

    @Test
    void concurrentDeliveriesAreClaimedAtomically() throws Exception {
        var event = event();
        var payload = json.writeValueAsBytes(event);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> { start.await(); listener.handleEvent(message(payload)); return true; });
            var b = pool.submit(() -> { start.await(); listener.handleEvent(message(payload)); return true; });
            start.countDown();
            a.get(10, TimeUnit.SECONDS);
            b.get(10, TimeUnit.SECONDS);
        }
        assertThat(count("audit_entries", event)).isOne();
        assertThat(count("processed_messages", event)).isOne();
    }

    @Test
    void effectFailureRollsBackInboxAndAllowsRetry() {
        var event = event();
        jdbc.execute("ALTER TABLE audit_entries ADD CONSTRAINT test_reject_audit CHECK (event_id <> '"
                + event.metadata().eventId() + "')");
        try {
            assertThatThrownBy(() -> listener.handleEvent(message(json.writeValueAsBytes(event))))
                    .isInstanceOf(RuntimeException.class);
            assertThat(count("processed_messages", event)).isZero();
            assertThat(count("audit_entries", event)).isZero();
        } finally {
            jdbc.execute("ALTER TABLE audit_entries DROP CONSTRAINT test_reject_audit");
        }
        listener.handleEvent(message(json.writeValueAsBytes(event)));
        assertThat(count("audit_entries", event)).isOne();
        assertThat(count("processed_messages", event)).isOne();
    }

    @Test
    void unknownOptionalFieldIsAccepted() {
        var event = event();
        ObjectNode payload = (ObjectNode) json.valueToTree(event);
        payload.put("optionalProducerField", "value");
        ((ObjectNode) payload.get("payload")).put("stadium", "New stadium");
        listener.handleEvent(message(json.writeValueAsBytes(payload)));
        assertThat(count("audit_entries", event)).isOne();
    }

    @Test
    void invalidPayloadIsDeadLettered() {
        rabbit.send(RoutingKeys.EXCHANGE, RoutingKeys.MATCH_CREATED,
                message("{\"invalid\":true}".getBytes(StandardCharsets.UTF_8)));
        Message dead = rabbit.receive(RabbitMQConfig.AUDIT_DLQ, 15000);
        assertThat(dead).isNotNull();
        assertThat(new String(dead.getBody(), StandardCharsets.UTF_8)).contains("invalid");
    }
}
