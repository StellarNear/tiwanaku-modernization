package com.apogames.tiwanaku.server;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/saves")
public final class SavedGameController {
    private final AttemptService attempts;

    public SavedGameController(AttemptService attempts) { this.attempts = attempts; }

    public record SaveRequest(@NotBlank @Size(min = 16, max = 128) String editorSessionId,
                              @NotNull Long expectedRevision,
                              @NotNull @Pattern(regexp = "[A-Za-z]{0,3}") String playerTag) { }
    public record LoadRequest(@NotBlank @Size(max = 128) String requestId,
                              @NotBlank @Size(min = 16, max = 128) String editorSessionId) { }
    public record WheelNotesRequest(@NotBlank @Size(min = 16, max = 128) String editorSessionId,
                                    @NotNull int[] notes) { }
    public record DeletedUnfinished(List<String> deletedAttemptIds, List<AttemptService.UnfinishedGame> entries) { }

    @PostMapping("/attempts/{id}/wheel-notes")
    public AttemptSnapshot wheelNotes(@PathVariable("id") UUID id, @Valid @RequestBody WheelNotesRequest request) {
        return attempts.saveWheelNotes(id, request);
    }

    @GetMapping
    public List<AttemptService.SavedGame> list() { return attempts.savedGames(); }

    @GetMapping("/unfinished")
    public List<AttemptService.UnfinishedGame> unfinished() { return attempts.unfinishedGames(); }

    @PostMapping("/unfinished/{id}/load")
    public AttemptSnapshot loadUnfinished(@PathVariable("id") UUID id, @Valid @RequestBody LoadRequest request) {
        return attempts.loadUnfinishedGame(id, request);
    }

    @DeleteMapping("/unfinished/{id}")
    public DeletedUnfinished deleteUnfinished(@PathVariable("id") UUID id, @RequestParam("confirmed") boolean confirmed) {
        if (!confirmed) throw ApiException.badRequest("Permanent unfinished game deletion requires confirmation");
        var deleted = attempts.deleteUnfinishedGame(id);
        return new DeletedUnfinished(deleted, attempts.unfinishedGames());
    }

    @PostMapping("/attempts/{id}")
    public List<AttemptService.SavedGame> save(@PathVariable("id") UUID id, @Valid @RequestBody SaveRequest request) {
        attempts.saveGame(id, request);
        return attempts.savedGames();
    }

    @PostMapping("/{id}/load")
    public AttemptSnapshot load(@PathVariable("id") String id, @Valid @RequestBody LoadRequest request) {
        return attempts.loadGame(id, request);
    }

    @DeleteMapping("/{id}")
    public List<AttemptService.SavedGame> delete(@PathVariable("id") String id) {
        attempts.deleteGame(id);
        return attempts.savedGames();
    }
}
