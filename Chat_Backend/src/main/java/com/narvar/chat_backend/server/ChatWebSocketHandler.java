package com.narvar.chat_backend.server;

import com.narvar.chat_backend.dto.ChatEvent;
import com.narvar.chat_backend.dto.ChatRequest;
import com.narvar.chat_backend.dto.UserProfile;
import com.narvar.chat_backend.repository.ChatMessageRepository;
import com.narvar.chat_backend.repository.UserProfileRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.type.LogicalType;

import java.io.IOException;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;

@Slf4j
@Component
class ChatWebSocketHandler extends TextWebSocketHandler {

    private static final int MAX_MESSAGE_SIZE = 4096;
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .withCoercionConfig(LogicalType.Textual, config -> config
                    .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
                    .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
                    .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail))
            .build();

    private final ChatMessageRepository messages;
    private final UserProfileRepository profiles;
    private final Map<String, Connection> connections = new HashMap<>();

    ChatWebSocketHandler(ChatMessageRepository messages, UserProfileRepository profiles) {
        this.messages = messages;
        this.profiles = profiles;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws IOException {
        String userId = UriComponentsBuilder.fromUri(session.getUri()).build().getQueryParams().getFirst("userId");
        UUID profileId;
        try {
            profileId = userId == null ? null : UUID.fromString(userId);
        } catch (IllegalArgumentException invalidId) {
            session.close(CloseStatus.POLICY_VIOLATION.withReason("Invalid profile ID"));
            return;
        }
        UserProfile profile = profileId == null ? null : profiles.findById(profileId).orElse(null);
        if (profile == null) {
            session.close(CloseStatus.POLICY_VIOLATION.withReason("Select an existing profile"));
            return;
        }
        session.setTextMessageSizeLimit(MAX_MESSAGE_SIZE);
        addConnection(session, profile);
    }

    private synchronized void addConnection(WebSocketSession session, UserProfile profile) {
        Connection connection = new Connection(session, profile);
        connection.send(JSON.writeValueAsString(new ChatEvent.Connected(profile.userId(), profile.username())));
        connections.put(session.getId(), connection);
        connection.writer.start();
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        Connection connection = getConnection(session);
        String payload = message.getPayload();
        if (connection != null && !connection.stopping.get() && !payload.isBlank()) {
            connection.handleRequest(payload);
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        Connection connection = removeConnection(session);
        if (connection != null) {
            connection.stopWriter();
        }
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable failure) {
        log.debug("Chat transport error for session {}", session.getId(), failure);
        Connection connection = getConnection(session);
        if (connection != null) {
            connection.disconnect(CloseStatus.SERVER_ERROR);
        }
    }

    private synchronized void publish(Connection sender, UUID messageId, String text, Instant timestamp) {
        String acknowledgment = JSON.writeValueAsString(
                new ChatEvent.MessageAccepted(messageId));
        String message = JSON.writeValueAsString(
                new ChatEvent.MessageCreated(messageId, sender.profile.userId(), sender.profile.username(), text, timestamp));
        sender.send(acknowledgment);
        connections.values().forEach(connection -> connection.send(message));
    }

    private synchronized Connection getConnection(WebSocketSession session) {
        return connections.get(session.getId());
    }

    private synchronized Connection removeConnection(WebSocketSession session) {
        return connections.remove(session.getId());
    }

    private final class Connection {
        private final WebSocketSession session;
        private final UserProfile profile;
        // A single writer serializes sends and keeps socket I/O out of the room lock.
        private final BlockingQueue<String> outgoing = new ArrayBlockingQueue<>(256);
        private final AtomicBoolean stopping = new AtomicBoolean();
        private final Thread writer;

        Connection(WebSocketSession session, UserProfile profile) {
            this.session = session;
            this.profile = profile;
            writer = Thread.ofVirtual().unstarted(this::writeMessages);
        }

        private void handleRequest(String line) {
            ChatRequest request;
            try {
                request = JSON.readValue(line, ChatRequest.class);
            } catch (JacksonException invalidRequest) {
                sendError("invalid_request", "Expected one JSON object with string fields.");
                return;
            }

            if (request == null) {
                sendError("invalid_request", "Expected a JSON object.");
                return;
            }
            if ("send_message".equals(request.type())) {
                saveAndPublish(request.text());
            } else {
                sendError("unsupported_type", "Expected type send_message.");
            }
        }

        private void saveAndPublish(String text) {
            if (text == null || text.isBlank()) {
                sendError("invalid_text", "text must contain a non-whitespace character.");
                return;
            }
            UUID messageId = UUID.randomUUID();
            Instant timestamp;
            try {
                timestamp = messages.save(messageId, profile.userId(), text);
            } catch (DataAccessException failure) {
                log.warn("Could not save chat message {}: {}", messageId, failure.getClass().getSimpleName());
                sendError("storage_error", "Could not save the message.");
                return;
            }
            publish(this, messageId, text, timestamp);
        }

        private void sendError(String code, String message) {
            send(JSON.writeValueAsString(new ChatEvent.Error(code, message)));
        }

        private void send(String message) {
            if (!stopping.get() && !outgoing.offer(message) && stopping.compareAndSet(false, true)) {
                Thread.startVirtualThread(() -> disconnect(CloseStatus.SESSION_NOT_RELIABLE));
            }
        }

        private void writeMessages() {
            try {
                while (!stopping.get()) {
                    session.sendMessage(new TextMessage(outgoing.take()));
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (IOException | IllegalStateException failure) {
                log.debug("Could not send chat event for session {}", session.getId(), failure);
                disconnect(CloseStatus.SERVER_ERROR);
            }
        }

        private void stopWriter() {
            stopping.set(true);
            if (Thread.currentThread() != writer) {
                writer.interrupt();
            }
        }

        private void disconnect(CloseStatus status) {
            if (removeConnection(session) == null) {
                return;
            }
            stopWriter();
            try {
                session.close(status);
            } catch (IOException failure) {
                log.debug("Could not close chat session {}", session.getId(), failure);
            }
        }
    }
}
