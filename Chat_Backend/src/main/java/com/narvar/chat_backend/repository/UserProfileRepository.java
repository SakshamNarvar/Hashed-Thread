package com.narvar.chat_backend.repository;

import com.narvar.chat_backend.dto.UserProfile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

@Repository
public class UserProfileRepository {

    private final JdbcClient jdbc;

    public UserProfileRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public UserProfile findOrCreate(String username) {
        String usernameKey = username.toLowerCase(Locale.ROOT);
        return jdbc.sql("""
                INSERT INTO users (id, username, username_key)
                VALUES (:id, :username, :usernameKey)
                ON CONFLICT (username_key) DO NOTHING
                RETURNING id AS user_id, username
                """)
                .param("id", UUID.randomUUID())
                .param("username", username)
                .param("usernameKey", usernameKey)
                .query(UserProfile.class)
                .optional()
                .orElseGet(() -> jdbc.sql("SELECT id AS user_id, username FROM users WHERE username_key = :usernameKey")
                        .param("usernameKey", usernameKey)
                        .query(UserProfile.class)
                        .single());
    }

    public Optional<UserProfile> findById(UUID userId) {
        return jdbc.sql("SELECT id AS user_id, username FROM users WHERE id = :id")
                .param("id", userId)
                .query(UserProfile.class)
                .optional();
    }
}
