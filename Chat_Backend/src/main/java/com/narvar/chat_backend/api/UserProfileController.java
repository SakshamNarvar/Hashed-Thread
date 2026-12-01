package com.narvar.chat_backend.api;

import com.narvar.chat_backend.dto.UserProfile;
import com.narvar.chat_backend.dto.UserSignIn;
import com.narvar.chat_backend.repository.UserProfileRepository;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

import java.util.regex.Pattern;

@RestController
@RequestMapping("/api/profiles")
public class UserProfileController {

    private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9_-]{1,24}");
    private final UserProfileRepository profiles;

    public UserProfileController(UserProfileRepository profiles) {
        this.profiles = profiles;
    }

    @PostMapping
    public UserProfile findOrCreate(@RequestBody UserSignIn request) {
        String username = request.username();
        if (username == null || username.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Username is required.");
        }
        if (!USERNAME.matcher(username).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Use 1 to 24 letters, digits, underscores, or hyphens for the username.");
        }
        return profiles.findOrCreate(username);
    }

}
