package com.narvar.chat_backend.server;

import com.narvar.chat_backend.dto.ChatEvent;
import com.narvar.chat_backend.dto.ChatRequest;
import com.narvar.chat_backend.repository.ChatMessageRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;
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
import java.util.regex.Pattern;

@Slf4j
@Component
class ChatWebSocketHandler extends TextWebSocketHandler {

    private static final int MAX_MESSAGE_SIZE = 4096;
    private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9_-]{1,24}");
    private static final Pattern GUEST_USERNAME = Pattern.compile("guest-[0-9]+", Pattern.CASE_INSENSITIVE);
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
    private final Map<String, Connection> connections = new HashMap<>();
    private long nextGuest = 1;

    ChatWebSocketHandler(ChatMessageRepository messages) {
        this.messages = messages;
    }

    @Override
    public synchronized void afterConnectionEstablished(WebSocketSession session) {
        session.setTextMessageSizeLimit(MAX_MESSAGE_SIZE);
        Connection connection = new Connection(session, "guest-" + nextGuest++);
        connection.send(JSON.writeValueAsString(new ChatEvent.Connected(connection.username)));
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
                new ChatEvent.MessageCreated(messageId, sender.username, text, timestamp));
        sender.send(acknowledgment);
        connections.values().forEach(connection -> connection.send(message));
    }

    private synchronized void changeUsername(Connection requester, String username) {
        if (username == null || !USERNAME.matcher(username).matches()) {
            requester.sendError("invalid_username", "Use 1 to 24 letters, digits, underscores, or hyphens.");
        } else if (GUEST_USERNAME.matcher(username).matches()) {
            requester.sendError("reserved_username", "Names like guest-1 are assigned by the server.");
        } else if (connections.values().stream().anyMatch(
                connection -> connection != requester && connection.username.equalsIgnoreCase(username))) {
            requester.sendError("username_taken", "That username is already in use.");
        } else {
            requester.username = username;
            requester.send(JSON.writeValueAsString(new ChatEvent.UsernameChanged(username)));
        }
    }

    private synchronized Connection getConnection(WebSocketSession session) {
        return connections.get(session.getId());
    }

    private synchronized Connection removeConnection(WebSocketSession session) {
        return connections.remove(session.getId());
    }

    private final class Connection {
        private final WebSocketSession session;
        private String username;
        // A single writer serializes sends and keeps socket I/O out of the room lock.
        private final BlockingQueue<String> outgoing = new ArrayBlockingQueue<>(256);
        private final AtomicBoolean stopping = new AtomicBoolean();
        private final Thread writer;

        Connection(WebSocketSession session, String username) {
            this.session = session;
            this.username = username;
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
            switch (request.type()) {
                case "send_message" -> saveAndPublish(request.text());
                case "username_change" -> changeUsername(this, request.text());
                case null, default -> sendError("unsupported_type", "Expected type send_message or username_change.");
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
                timestamp = messages.save(messageId, username, text);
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
