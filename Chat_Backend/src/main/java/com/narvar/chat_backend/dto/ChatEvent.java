package com.narvar.chat_backend.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.annotation.JsonTypeName;

import java.time.Instant;
import java.util.UUID;

@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
public sealed interface ChatEvent {

    @JsonTypeName("connected")
    record Connected(String username) implements ChatEvent {
    }

    @JsonTypeName("username_changed")
    record UsernameChanged(String username) implements ChatEvent {
    }

    @JsonTypeName("message_accepted")
    record MessageAccepted(UUID messageId) implements ChatEvent {
    }

    @JsonTypeName("message_created")
    record MessageCreated(UUID messageId, String sender, String text,
                          @JsonFormat(shape = JsonFormat.Shape.STRING) Instant timestamp) implements ChatEvent {
    }

    @JsonTypeName("error")
    record Error(String code, String message) implements ChatEvent {
    }
}
