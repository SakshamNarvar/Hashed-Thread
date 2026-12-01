package com.narvar.chat_backend.repository;

import com.narvar.chat_backend.dto.ChatEvent;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@Repository
public class ChatMessageRepository {

    private final JdbcClient jdbc;

    public ChatMessageRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Instant save(UUID id, UUID sender, String text) {
        return jdbc.sql("""
                INSERT INTO chat_messages (id, sender, body)
                VALUES (:id, :sender, :body)
                RETURNING created_at
                """)
                .param("id", id)
                .param("sender", sender.toString())
                .param("body", text)
                .query((row, index) -> row.getObject("created_at", OffsetDateTime.class).toInstant())
                .single();
    }

    public List<ChatEvent.MessageCreated> findAll() {
        return jdbc.sql("""
                SELECT m.id, u.id AS sender_id, COALESCE(u.username, m.sender) AS sender, m.body, m.created_at
                FROM chat_messages m
                LEFT JOIN users u ON u.id::text = m.sender
                ORDER BY m.created_at, m.id
                """)
                .query((row, index) -> new ChatEvent.MessageCreated(
                        row.getObject("id", UUID.class),
                        row.getObject("sender_id", UUID.class),
                        row.getString("sender"),
                        row.getString("body"),
                        row.getObject("created_at", OffsetDateTime.class).toInstant()))
                .list();
    }
}
