package com.narvar.chat_backend.api;

import com.narvar.chat_backend.dto.ChatEvent;
import com.narvar.chat_backend.repository.ChatMessageRepository;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/messages")
public class ChatMessageController {

    private final ChatMessageRepository messages;

    public ChatMessageController(ChatMessageRepository messages) {
        this.messages = messages;
    }

    @PostMapping("/get-all")
    public List<ChatEvent.MessageCreated> getAllMessages() {
        return messages.findAll();
    }
}
