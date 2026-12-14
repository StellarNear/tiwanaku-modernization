package com.apogames.tiwanaku.server;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.UUID;

public record CreateAttemptRequest(
        @NotBlank @Size(max = 128) String requestId,
        UUID generationJobId,
        @NotBlank @Size(min = 16, max = 128) String editorSessionId,
        UUID restartAttemptId,
        @jakarta.validation.constraints.Pattern(regexp = "[A-Za-z]{0,3}") String playerTag,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        @Size(max = PuzzleCode.MAX_LENGTH) String shareCode) {
    public CreateAttemptRequest(String requestId, UUID generationJobId, String editorSessionId,
                                UUID restartAttemptId, String playerTag) {
        this(requestId, generationJobId, editorSessionId, restartAttemptId, playerTag, null);
    }

    public CreateAttemptRequest(String requestId, UUID generationJobId, String editorSessionId) {
        this(requestId, generationJobId, editorSessionId, null, null);
    }

    public CreateAttemptRequest(String requestId, UUID generationJobId, String editorSessionId, UUID restartAttemptId) {
        this(requestId, generationJobId, editorSessionId, restartAttemptId, null);
    }
}
