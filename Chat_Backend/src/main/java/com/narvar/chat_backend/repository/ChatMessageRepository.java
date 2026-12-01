package com.narvar.chat_backend.repository;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;

@Repository
public class ChatMessageRepository {

    private final JdbcClient jdbc;

    public ChatMessageRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Instant save(UUID id, String sender, String text) {
        return jdbc.sql("""
                INSERT INTO chat_messages (id, sender, body)
                VALUES (:id, :sender, :body)
                RETURNING created_at
                """)
                .param("id", id)
                .param("sender", sender)
                .param("body", text)
                .query((row, index) -> row.getObject("created_at", OffsetDateTime.class).toInstant())
                .single();
    }
}
