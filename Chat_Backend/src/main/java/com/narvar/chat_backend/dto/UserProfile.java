package com.narvar.chat_backend.dto;

import lombok.Getter;

import java.util.UUID;

public record UserProfile(UUID userId, String username) {
}
