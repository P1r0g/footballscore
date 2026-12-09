package edu.rutmiit.demo.auditservice.listener;

import edu.rutmiit.demo.auditservice.model.AuditEntry;
import edu.rutmiit.demo.auditservice.storage.AuditStorage;
import edu.rutmiit.demo.events.MatchEvent;
import edu.rutmiit.demo.events.EventMetadata;
import edu.rutmiit.demo.events.TeamEvent;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import java.time.Instant;

/**
 * Единый слушатель всех доменных событий из RabbitMQ.
 *
 * Принимает «сырое» AMQP-сообщение (Message) и десериализует его вручную.
 * Это необходимо, потому что EventEnvelope<T> — generic тип, и Jackson
 * не может определить конкретный подтип T при автоматической десериализации.
 *
 * Промышленная альтернатива:
 * - отдельные очереди для разных типов событий (не generic listener),
 * - Spring Cloud Stream с content-type routing,
 * - Apache Avro/Protobuf с Schema Registry.
 */
@Component
public class AuditEventListener {

    private static final Logger log = LoggerFactory.getLogger(AuditEventListener.class);

    private final AuditStorage auditStorage;
    private final JsonMapper jsonMapper;

    private final MeterRegistry meters;

    public AuditEventListener(AuditStorage auditStorage, JsonMapper jsonMapper, MeterRegistry meters) {
        this.auditStorage = auditStorage;
        this.jsonMapper = jsonMapper;
        this.meters = meters;
    }

    /**
     * Принимает все события из очереди q.audit.events.
     *
     * Десериализация выполняется в два этапа:
     * 1. Парсим JSON в дерево узлов (JsonNode) — быстро и безопасно.
     * 2. Извлекаем metadata и определяем тип payload по полю eventType.
     * 3. Десериализуем payload в конкретный record по выявленному типу.
     */
    @RabbitListener(queues = "q.audit.events", messageConverter = "")
    public void handleEvent(Message message) {
        meters.counter("footballscore.audit.attempts").increment();
        try {
            byte[] body = message.getBody();
            JsonNode root = jsonMapper.readTree(body);

            if (root == null || !root.isObject() || root.get("metadata") == null
                    || !root.get("metadata").isObject() || root.get("payload") == null
                    || !root.get("payload").isObject()) {
                throw new IllegalArgumentException("Некорректный конверт события");
            }
            EventMetadata metadata = jsonMapper.treeToValue(root.get("metadata"), EventMetadata.class);
            UUID.fromString(metadata.eventId());
            Objects.requireNonNull(metadata.timestamp(), "timestamp");
            if (metadata.source() == null || metadata.source().isBlank()
                    || metadata.eventType() == null || metadata.eventType().isBlank()) {
                throw new IllegalArgumentException("Некорректные метаданные события");
            }
            String description = buildDescription(metadata.eventType(), root.get("payload"));

            var saved = auditStorage.saveOnce(new AuditEntry(
                    0,
                    metadata.eventId(),
                    metadata.eventType(),
                    metadata.source(),
                    metadata.timestamp(),
                    Instant.now(),
                    description
            ));

            if (saved.isEmpty()) {
                meters.counter("footballscore.audit.events", "result", "duplicate").increment();
                log.info("Duplicate event: eventId={}", metadata.eventId());
                return;
            }
            meters.counter("footballscore.audit.events", "result", "processed").increment();
            log.info("[AUDIT #{}] {} | eventId={} | {}", saved.get().sequenceNumber(),
                    metadata.eventType(), metadata.eventId(), description);

        } catch (Exception e) {
            log.error("Ошибка обработки события: {}", e.getMessage(), e);
            // Исключение пробросится, сообщение уйдёт в DLQ после исчерпания retries
            throw new RuntimeException("Не удалось обработать событие", e);
        }
    }

    /**
     * Формирует человекочитаемое описание события для аудит-лога.
     *
     * Десериализует payload в конкретный тип на основе eventType,
     * затем формирует описание через pattern matching по sealed interface.
     */
    private String buildDescription(String eventType, JsonNode payloadNode) throws Exception {
        return switch (eventType) {
            case "match.created" -> {
                MatchEvent.Created e = jsonMapper.treeToValue(payloadNode, MatchEvent.Created.class);
                Objects.requireNonNull(e.matchId(), "matchId");
                Objects.requireNonNull(e.homeTeamId(), "homeTeamId");
                Objects.requireNonNull(e.awayTeamId(), "awayTeamId");
                Objects.requireNonNull(e.homeTeamName(), "homeTeamName");
                Objects.requireNonNull(e.awayTeamName(), "awayTeamName");
                Objects.requireNonNull(e.status(), "status");
                yield String.format("Создан матч  %s - %s",
                        e.homeTeamName(), e.awayTeamName());
            }
            case "match.deleted" -> {
                MatchEvent.Deleted e = jsonMapper.treeToValue(payloadNode, MatchEvent.Deleted.class);
                yield String.format("Удален матч %s - %s", e.homeTeamName(), e.awayTeamName());
            }
            case "match.status.changed" -> {
                MatchEvent.StatusChanged e = jsonMapper.treeToValue(payloadNode, MatchEvent.StatusChanged.class);
                yield String.format("Изменено состояние матча (id - %d) с %s на %s",
                        e.matchId(),
                        e.oldStatus().getDescription(),
                        e.newStatus().getDescription());
            }
            case "match.goal.scored" -> {
                MatchEvent.GoalScored e = jsonMapper.treeToValue(payloadNode, MatchEvent.GoalScored.class);
                yield String.format("Гол забит командой %s: счёт в матче %d - %d", e.teamName(), e.homeScore(), e.awayScore());
            }case "team.created" -> {
                TeamEvent.Created e = jsonMapper.treeToValue(payloadNode, TeamEvent.Created.class);
                yield String.format("Команда %s из страны %s с тренером %s создана", e.name(), e.country(), e.coach());
            }case "team.updated" -> {
                TeamEvent.Updated e = jsonMapper.treeToValue(payloadNode, TeamEvent.Updated.class);
                yield String.format("Команда %s изменена", e.name());
            }case "team.deleted" -> {
                TeamEvent.Deleted e = jsonMapper.treeToValue(payloadNode, TeamEvent.Deleted.class);
                yield String.format("Команда %s удалена", e.teamName());
            }
//            case "match.enriched" -> {
//                MatchEvent.Enriched e = jsonMapper.treeToValue(payloadNode, MatchEvent.Enriched.class);
//                yield String.format("Книга обогащена id=%d «%s» (время чтения: %dмин, сложность: %s, балл: %.1f, эпоха: %s)",
//                        e.bookId(), e.title(), e.estimatedReadingMinutes(),
//                        e.difficultyLevel(), e.recommendationScore(), e.eraClassification());
//            }
            default -> "Неизвестное событие: " + eventType;
        };
    }
}
