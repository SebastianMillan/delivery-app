package com.deliverysl.luxurydelivery.messaging.repository;

import com.deliverysl.luxurydelivery.messaging.dto.AssignmentMessage;
import com.deliverysl.luxurydelivery.messaging.dto.AssignmentMessage.Send;
import com.deliverysl.luxurydelivery.messaging.dto.AssignmentMessage.Sender;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@Profile("postgres & dispatch & assignment-chat")
@RequiredArgsConstructor
public class AssignmentMessageRepository {
    private static final String FIELDS = "message_id, client_message_id, sequence, sender, message_text, created_at";
    private static final RowMapper<AssignmentMessage> MESSAGE = (row, index) -> new AssignmentMessage(
            row.getObject("message_id", UUID.class), row.getObject("client_message_id", UUID.class),
            row.getInt("sequence"), Sender.valueOf(row.getString("sender")), row.getString("message_text"),
            row.getObject("created_at", OffsetDateTime.class).toInstant());

    private final JdbcClient jdbc;
    private final JdbcTemplate template;

    public Optional<AssignmentMessage> findByRequest(UUID assignmentId, long actorId, UUID clientMessageId) {
        return jdbc.sql("SELECT " + FIELDS + """
                 FROM assignment_message
                 WHERE assignment_id = :assignment AND actor_id = :actor AND client_message_id = :clientMessage
                """).param("assignment", assignmentId).param("actor", actorId)
                .param("clientMessage", clientMessageId).query(MESSAGE).optional();
    }

    public int nextSequence(UUID assignmentId) {
        return jdbc.sql("""
                SELECT COALESCE(MAX(sequence), 0) + 1
                FROM assignment_message WHERE assignment_id = :assignment
                """).param("assignment", assignmentId).query(Integer.class).single();
    }

    public AssignmentMessage insert(UUID assignmentId, long actorId, Sender sender, Send request, int sequence) {
        // Bind directly so the submitted text does not pass through Spring's parameter-value tracing.
        return template.query("""
                INSERT INTO assignment_message
                    (assignment_id, sequence, message_id, actor_id, client_message_id, sender, message_text, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, clock_timestamp())
                RETURNING
                """ + FIELDS, statement -> {
            statement.setObject(1, assignmentId);
            statement.setInt(2, sequence);
            statement.setObject(3, UUID.randomUUID());
            statement.setLong(4, actorId);
            statement.setObject(5, request.clientMessageId());
            statement.setString(6, sender.name());
            statement.setString(7, request.text());
        }, rows -> {
            if (!rows.next()) {
                throw new IllegalStateException("Message insert returned no row");
            }
            return MESSAGE.mapRow(rows, 0);
        });
    }

    public List<AssignmentMessage> history(UUID assignmentId, int after, int limit) {
        return jdbc.sql("SELECT " + FIELDS + """
                 FROM assignment_message WHERE assignment_id = :assignment AND sequence > :after
                 ORDER BY sequence LIMIT :limit
                """).param("assignment", assignmentId).param("after", after).param("limit", limit)
                .query(MESSAGE).list();
    }
}
