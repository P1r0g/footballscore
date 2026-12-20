package edu.rutmiit.demo.demorest;

import edu.rutmiit.demo.demorest.event.OutboxRelay;
import edu.rutmiit.demo.demorest.event.OutboxStore;
import edu.rutmiit.demo.demorest.service.MatchService;
import edu.rutmiit.demo.events.RoutingKeys;
import edu.rutmiit.demo.footballscoreapicontract.dto.match.MatchRequest;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.*;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;

@SpringBootTest(properties = {"AUDIT_CLIENT_SECRET=test", "app.outbox.enabled=false", "management.server.port=0"})
@Testcontainers
class OutboxIntegrationTest {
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

    @Autowired MatchService matches;
    @Autowired JdbcTemplate jdbc;
    @Autowired OutboxStore outbox;
    @Autowired RabbitTemplate rabbit;
    @Autowired MeterRegistry meters;
    @Autowired PlatformTransactionManager transactions;
    private MatchRequest request;

    @BeforeEach
    void prepare() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("editor", "test",
                        List.of(new SimpleGrantedAuthority("ROLE_EDITOR"))));
        request = new MatchRequest(team(), team());
    }

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
    }

    private Long team() {
        return jdbc.queryForObject("""
                INSERT INTO teams(name,country,coach) VALUES (?, 'Test', 'Test')
                RETURNING id
                """, Long.class, UUID.randomUUID().toString());
    }

    private int events(Long matchId) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM outbox_events
                WHERE payload::jsonb -> 'payload' ->> 'matchId' = ?
                """, Integer.class, matchId.toString());
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }

    @Test
    void matchAndOutboxCommitTogether() {
        Long id = matches.createMatch(request).getId();
        assertThat(events(id)).isOne();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM matches WHERE id=?", Integer.class, id)).isOne();
    }

    @Test
    void outboxFailureRollsBackMatch() {
        int beforeMatches = count("matches");
        int beforeEvents = count("outbox_events");
        jdbc.execute("ALTER TABLE outbox_events ADD CONSTRAINT test_reject_outbox CHECK (false) NOT VALID");
        try {
            assertThatThrownBy(() -> matches.createMatch(request)).isInstanceOf(RuntimeException.class);
        } finally {
            jdbc.execute("ALTER TABLE outbox_events DROP CONSTRAINT test_reject_outbox");
        }
        assertThat(count("matches")).isEqualTo(beforeMatches);
        assertThat(count("outbox_events")).isEqualTo(beforeEvents);
    }

    @Test
    void outerRollbackRemovesBothRows() {
        Long id = new TransactionTemplate(transactions).execute(status -> {
            Long matchId = matches.createMatch(request).getId();
            assertThat(events(matchId)).isOne();
            status.setRollbackOnly();
            return matchId;
        });
        assertThat(events(id)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM matches WHERE id=?", Integer.class, id)).isZero();
    }

    @Test
    void mandatoryReturnRemainsPendingThenSameEventIsDelivered() {
        // Изолируем одну запись для проверки relay.
        jdbc.update("UPDATE outbox_events SET next_attempt_at=clock_timestamp()+interval '1 day'");
        Long matchId = matches.createMatch(request).getId();
        UUID id = jdbc.queryForObject("""
                SELECT id FROM outbox_events WHERE payload::jsonb->'payload'->>'matchId'=?
                """, UUID.class, matchId.toString());

        RabbitAdmin admin = new RabbitAdmin(rabbit);
        TopicExchange exchange = new TopicExchange(RoutingKeys.EXCHANGE, true, false);
        admin.declareExchange(exchange);
        var relay = new OutboxRelay(outbox, rabbit, meters);
        relay.publishBatch();
        assertThat(jdbc.queryForObject("SELECT published_at IS NULL FROM outbox_events WHERE id=?", Boolean.class, id)).isTrue();

        Queue queue = QueueBuilder.durable("test.outbox." + UUID.randomUUID()).build();
        admin.declareQueue(queue);
        admin.declareBinding(BindingBuilder.bind(queue).to(exchange).with(RoutingKeys.MATCH_CREATED));
        try {
            jdbc.update("UPDATE outbox_events SET next_attempt_at=clock_timestamp() WHERE id=?", id);
            relay.publishBatch();
            Message received = rabbit.receive(queue.getName(), 5000);
            assertThat(received).isNotNull();
            assertThat(received.getMessageProperties().getMessageId()).isEqualTo(id.toString());
            assertThat(received.getMessageProperties().getReceivedDeliveryMode()).isEqualTo(MessageDeliveryMode.PERSISTENT);
            assertThat(jdbc.queryForObject("SELECT published_at IS NOT NULL FROM outbox_events WHERE id=?", Boolean.class, id)).isTrue();
        } finally {
            admin.deleteQueue(queue.getName());
        }
    }
}
