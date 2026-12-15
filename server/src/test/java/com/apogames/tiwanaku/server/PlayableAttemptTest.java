package com.apogames.tiwanaku.server;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
class PlayableAttemptTest {
    @Autowired AttemptService service;
    @Autowired JdbcTemplate jdbc;
    @Autowired FakeClock clock;
    @Autowired HistoryService history;
    @Autowired StoreJson json;
    private UUID id;
    private static final String EDITOR = "playable-test-editor";

    @TestConfiguration
    static class Configuration {
        @Bean @Primary FakeClock fakeClock() {
            return new FakeClock();
        }
    }

    static class FakeClock extends GameplayClock {
        private long millis;
        private String process = "test-process";
        @Override public Instant now() { return Instant.parse("2026-10-27T12:00:00Z").plusMillis(millis); }
        @Override public long nanos() { return millis * 1_000_000; }
        @Override public String processId() { return process; }
        void advance(long delta) { millis += delta; }
    }

    @BeforeEach
    void fixture() {
        clock.millis = 0;
        clock.process = "test-process";
        UUID puzzle = UUID.randomUUID();
        id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO puzzles(puzzle_id,columns_count,rows_count,region_ids,givens,solution)
                VALUES (?,3,1,'[0,0,0]','[0,0,3]','[1,2,3]')
                """, puzzle.toString());
        jdbc.update("""
                INSERT INTO attempts(attempt_id,puzzle_id,values_snapshot,status,editor_session_id,editor_lease_expires_at)
                VALUES (?,?,'[0,0,3]','READY',?,?)
                """, id.toString(), puzzle.toString(), EDITOR, java.sql.Timestamp.from(clock.now().plusSeconds(15)));
    }

    private AttemptSnapshot current() { return service.get(id, EDITOR); }
    private AttemptSnapshot send(String type, Integer cell, Integer value) {
        return service.command(id, new AttemptCommand(UUID.randomUUID().toString(), current().revision(),
                EDITOR, AttemptCommand.CommandType.valueOf(type), cell, value));
    }
    private AttemptSnapshot timed(String type, long sequence, long elapsed) {
        return service.command(id, new AttemptCommand(UUID.randomUUID().toString(), current().revision(),
                EDITOR, AttemptCommand.CommandType.valueOf(type), null, null, sequence, elapsed));
    }

    private UUID unfinishedFixture(int editable, int filled) {
        UUID attemptId = UUID.randomUUID();
        UUID puzzleId = UUID.randomUUID();
        int cells = editable + 1;
        int[] givens = new int[cells];
        givens[editable] = cells;
        int[] values = givens.clone();
        java.util.Arrays.fill(values, 0, filled, 1);
        GameProgress progress = GameProgress.initial(cells, false);
        progress.started = filled > 0;
        progress.valueEntryCount = filled;
        jdbc.update("""
                INSERT INTO puzzles(puzzle_id,columns_count,rows_count,region_ids,givens,solution)
                VALUES (?,?,1,?,?,?)
                """, puzzleId.toString(), cells, json.write(new int[cells]), json.write(givens),
                json.write(java.util.stream.IntStream.rangeClosed(1, cells).toArray()));
        jdbc.update("""
                INSERT INTO attempts(attempt_id,puzzle_id,values_snapshot,status,editor_session_id,
                                     editor_lease_expires_at,game_id,move_count,progress_json)
                VALUES (?,?,?,'SUSPENDED',?,?,?,?,?)
                """, attemptId.toString(), puzzleId.toString(), json.write(values), EDITOR,
                java.sql.Timestamp.from(clock.now().plusSeconds(15)), attemptId.toString(), filled, json.write(progress));
        return attemptId;
    }

    @Test void unfinishedThresholdIncludesExactlyTwentyPercentWithoutRoundingOrCountingGivens() {
        UUID exact = unfinishedFixture(5, 1);
        UUID below = unfinishedFixture(6, 1);
        UUID above = unfinishedFixture(6, 2);
        var games = service.unfinishedGames();
        var twenty = games.stream().filter(game -> game.gameId().equals(exact.toString())).findFirst().orElseThrow();
        assertEquals(1, twenty.filledCells());
        assertEquals(5, twenty.editableCells());
        assertTrue(games.stream().noneMatch(game -> game.gameId().equals(below.toString())));
        assertTrue(games.stream().anyMatch(game -> game.gameId().equals(above.toString())));
    }

    @Test void startupCleanupDeletesLowProgressAndUnplayedGamesButProtectsCurrentManualAndCompletedGames() {
        UUID low = unfinishedFixture(6, 1);
        UUID unplayed = unfinishedFixture(6, 0);
        UUID exact = unfinishedFixture(5, 1);
        UUID manual = unfinishedFixture(6, 1);
        UUID active = unfinishedFixture(6, 0);
        UUID completed = unfinishedFixture(6, 1);
        jdbc.update("UPDATE attempts SET status='COMPLETED' WHERE attempt_id=?", completed.toString());
        var lowCopy = service.loadUnfinishedGame(low, new SavedGameController.LoadRequest("cleanup-copy-" + low, EDITOR));
        service.saveGame(manual, new SavedGameController.SaveRequest(EDITOR, 0L, "ABC"));
        var activeCopy = service.loadUnfinishedGame(active, new SavedGameController.LoadRequest("protect-current-" + active, EDITOR));
        String lowPuzzle = jdbc.queryForObject("SELECT puzzle_id FROM attempts WHERE attempt_id=?", String.class, low.toString());
        service.invalidatePreviousProcessLeases();
        for (UUID removed : new UUID[]{low, unplayed})
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM attempts WHERE attempt_id=?", Integer.class, removed.toString()));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM attempts WHERE attempt_id=?", Integer.class, lowCopy.attemptId()));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM creation_receipts WHERE attempt_id=?", Integer.class, lowCopy.attemptId()));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM puzzles WHERE puzzle_id=?", Integer.class, lowPuzzle));
        for (String kept : new String[]{exact.toString(), manual.toString(), active.toString(), activeCopy.attemptId(), completed.toString()})
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM attempts WHERE attempt_id=?", Integer.class, kept));
        assertEquals(activeCopy.attemptId(), jdbc.queryForObject("SELECT attempt_id FROM current_game WHERE singleton_id=1", String.class));
        assertTrue(service.savedGames().stream().anyMatch(game -> game.id().equals(manual.toString())));
        assertTrue(service.unfinishedGames().stream().noneMatch(game -> game.gameId().equals(manual.toString())));
        assertEquals(0, service.cleanupUnfinishedGames());
    }

    @Test void startupCleanupPreservesGamesWithUnreadableBoardJsonWithoutBlockingStartup() {
        UUID malformed = unfinishedFixture(6, 1);
        String puzzleId = jdbc.queryForObject("SELECT puzzle_id FROM attempts WHERE attempt_id=?",
                String.class, malformed.toString());
        String validValues = jdbc.queryForObject("SELECT values_snapshot FROM attempts WHERE attempt_id=?",
                String.class, malformed.toString());
        jdbc.update("UPDATE attempts SET values_snapshot='0,0,0,0,0,0,7' WHERE attempt_id=?", malformed.toString());

        try {
            assertDoesNotThrow(service::invalidatePreviousProcessLeases);
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM attempts WHERE attempt_id=?",
                    Integer.class, malformed.toString()));
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM puzzles WHERE puzzle_id=?",
                    Integer.class, puzzleId));
            assertTrue(service.unfinishedGames().stream()
                    .noneMatch(game -> game.gameId().equals(malformed.toString())));
        } finally {
            jdbc.update("UPDATE attempts SET values_snapshot=? WHERE attempt_id=?", validValues, malformed.toString());
        }
    }

    @Test void permanentDeletionRemovesCopiesSavesAndReceiptsButKeepsSharedPuzzlesAndCompletedGames() {
        UUID gameId = unfinishedFixture(5, 1);
        service.command(gameId, new AttemptCommand("delete-resume-" + gameId, 0, EDITOR,
                AttemptCommand.CommandType.RESUME, null, null));
        service.saveGame(gameId, new SavedGameController.SaveRequest(EDITOR, 1L, "ABC"));
        jdbc.update("MERGE INTO assisted_games(game_id) KEY(game_id) VALUES(?)", gameId.toString());
        var other = service.create(new CreateAttemptRequest("shared-puzzle-" + gameId, null, EDITOR, gameId));
        String puzzleId = other.puzzleId();
        var copy = service.loadUnfinishedGame(gameId, new SavedGameController.LoadRequest("delete-copy-" + gameId, EDITOR));
        var deleted = service.deleteUnfinishedGame(gameId);
        assertTrue(deleted.contains(gameId.toString()));
        assertTrue(deleted.contains(copy.attemptId()));
        for (String removed : deleted) {
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM attempts WHERE attempt_id=?", Integer.class, removed));
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM command_receipts WHERE attempt_id=?", Integer.class, removed));
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM creation_receipts WHERE attempt_id=?", Integer.class, removed));
        }
        assertNull(jdbc.queryForObject("SELECT attempt_id FROM current_game WHERE singleton_id=1", String.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM saved_games WHERE game_id=?", Integer.class, gameId.toString()));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM assisted_games WHERE game_id=?", Integer.class, gameId.toString()));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM puzzles WHERE puzzle_id=?", Integer.class, puzzleId));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM attempts WHERE attempt_id=?", Integer.class, other.attemptId()));
        service.deleteUnfinishedGame(UUID.fromString(other.attemptId()));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM puzzles WHERE puzzle_id=?", Integer.class, puzzleId));
        UUID completed = unfinishedFixture(5, 1);
        jdbc.update("UPDATE attempts SET status='COMPLETED' WHERE attempt_id=?", completed.toString());
        assertThrows(ApiException.class, () -> service.deleteUnfinishedGame(completed));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM attempts WHERE attempt_id=?", Integer.class, completed.toString()));
    }

    @Test void unfinishedGamesKeepReplacedProgressWithoutSpoilersAndResumeOncePerGameUntilCompletion() {
        jdbc.update("UPDATE current_game SET attempt_id=? WHERE singleton_id=1", id.toString());
        assertTrue(service.unfinishedGames().stream().noneMatch(game -> game.gameId().equals(id.toString())));
        send("TOGGLE_NOTE", 1, 1);
        assertTrue(service.unfinishedGames().stream().noneMatch(game -> game.gameId().equals(id.toString())));
        send("SET_VALUE", 0, 2);
        service.saveWheelNotes(id, new SavedGameController.WheelNotesRequest(EDITOR, new int[]{0, 2, 0}));
        send("CHECKPOINT", null, null);
        clock.advance(5000);
        timed("HEARTBEAT", 1, 5000);
        service.saveGame(id, new SavedGameController.SaveRequest(EDITOR, current().revision(), "ABC"));
        var before = service.unfinishedGames().stream().filter(game -> game.gameId().equals(id.toString()))
                .findFirst().orElseThrow();
        assertEquals(1, before.initialClueCount());
        assertEquals(1, before.filledCells());
        assertEquals(2, before.editableCells());
        assertEquals(5000, before.elapsedMillis());
        assertFalse(json.write(before).contains("wrongEntryCount"));
        assertFalse(json.write(before).contains("legacyAccuracy"));
        assertFalse(json.write(before).contains("solution"));
        var replacement = service.create(new CreateAttemptRequest("replacement-" + id, null, EDITOR, id));
        assertEquals(replacement.attemptId(), jdbc.queryForObject(
                "SELECT attempt_id FROM current_game WHERE singleton_id=1", String.class));
        assertTrue(service.unfinishedGames().stream().anyMatch(game -> game.gameId().equals(id.toString())));
        assertTrue(service.unfinishedGames().stream().noneMatch(game -> game.gameId().equals(replacement.attemptId())));
        var request = new SavedGameController.LoadRequest("resume-unfinished-" + id, EDITOR);
        var resumed = service.loadUnfinishedGame(id, request);
        assertEquals(resumed.attemptId(), service.loadUnfinishedGame(id, request).attemptId());
        assertEquals("SUSPENDED", resumed.status());
        assertArrayEquals(new int[]{2, 0, 3}, resumed.values());
        assertArrayEquals(new int[]{0, 1, 0}, resumed.progress().notes());
        assertArrayEquals(new int[]{0, 2, 0}, resumed.wheelNotes());
        assertEquals(5000, resumed.progress().elapsedMillis());
        assertEquals("ABC", resumed.playerTag());
        assertTrue(resumed.progress().hasCheckpoint());
        var entries = service.unfinishedGames().stream().filter(game -> game.gameId().equals(id.toString())).toList();
        assertEquals(1, entries.size());
        assertEquals(resumed.attemptId(), entries.getFirst().attemptId());
        UUID resumedId = UUID.fromString(resumed.attemptId());
        service.command(resumedId, new AttemptCommand("resume-edit-" + id, 0, EDITOR,
                AttemptCommand.CommandType.RESUME, null, null));
        service.command(resumedId, new AttemptCommand("new-progress-" + id, 1, EDITOR,
                AttemptCommand.CommandType.SET_VALUE, 0, 1));
        var latest = service.loadUnfinishedGame(id, new SavedGameController.LoadRequest("stale-list-" + id, EDITOR));
        assertArrayEquals(new int[]{1, 0, 3}, latest.values());
        assertEquals(1, service.unfinishedGames().stream().filter(game -> game.gameId().equals(id.toString())).count());
        UUID latestId = UUID.fromString(latest.attemptId());
        for (var edit : new AttemptCommand[]{
                new AttemptCommand("resume-play-" + id, 0, EDITOR, AttemptCommand.CommandType.RESUME, null, null),
                new AttemptCommand("finish-" + id, 1, EDITOR, AttemptCommand.CommandType.SET_VALUE, 1, 2)}) {
            service.command(latestId, edit);
        }
        assertTrue(service.unfinishedGames().stream().noneMatch(game -> game.gameId().equals(id.toString())));
        assertTrue(service.savedGames().stream().anyMatch(game -> game.id().equals(id.toString())));
        assertThrows(ApiException.class, () -> service.loadUnfinishedGame(id,
                new SavedGameController.LoadRequest("finished-load-" + id, EDITOR)));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void oldBoardsExposeStartingCluesAndCodesAcrossSavesHintsHistoryAndLogicalArchives(boolean clicks) {
        jdbc.update("UPDATE puzzles SET givens='[1,0,3]' WHERE puzzle_id=(SELECT puzzle_id FROM attempts WHERE attempt_id=?)",
                id.toString());
        jdbc.update("UPDATE attempts SET values_snapshot='[1,0,3]' WHERE attempt_id=?", id.toString());
        String code = current().shareCode();
        if (clicks) {
            var settings = new HistoryEntry.PuzzleSettings(3, 1, 5, "EASY", "7", "old-engine", "old-generator", "SQUARE");
            jdbc.update("UPDATE puzzles SET generation_json=? WHERE puzzle_id=(SELECT puzzle_id FROM attempts WHERE attempt_id=?)",
                    json.write(settings), id.toString());
            code = current().shareCode();
        }
        service.saveGame(id, new SavedGameController.SaveRequest(EDITOR, current().revision(), "ABC"));
        var save = service.savedGames().stream().filter(row -> row.id().equals(id.toString())).findFirst().orElseThrow();
        assertEquals(2, save.initialClueCount());
        assertEquals(0, save.filledCells());
        assertEquals(1, save.editableCells());
        assertEquals(code, save.shareCode());
        if (clicks) {
            send("CYCLE_VALUE", 1, 1);
            assertEquals(code, send("CYCLE_VALUE", 1, 1).shareCode());
        } else assertEquals(code, send("HINT", null, null).shareCode());
        var result = history.history("", "", "", "", "date-desc").entries().stream()
                .filter(entry -> entry.recordId().equals(id.toString())).findFirst().orElseThrow();
        assertEquals(2, result.initialClueCount());
        assertEquals(code, result.shareCode());
        assertEquals(2, jdbc.queryForObject("SELECT initial_clue_count FROM history_entries WHERE record_id=?",
                Integer.class, id.toString()));
        // Simulate history written before the feature, retaining its original immutable puzzle.
        jdbc.update("UPDATE history_entries SET initial_clue_count=NULL,share_code=NULL,puzzle_settings_json=NULL WHERE record_id=?", id.toString());
        var recovered = history.history("", "", "", "", "date-desc").entries().stream()
                .filter(entry -> entry.recordId().equals(id.toString())).findFirst().orElseThrow();
        assertEquals(result, recovered);
        String payload = json.write(new HistoryService.Payload(history.settings().settings(), java.util.List.of(recovered)));
        String archive = json.write(new HistoryService.Archive(1, StoreJson.checksum(payload), payload));
        jdbc.update("DELETE FROM history_entries WHERE record_id=?", id.toString());
        history.importSource(archive, "logical", history.preview(archive, "logical").fingerprint(), false);
        var imported = history.history("", "", "", "", "date-desc").entries().stream()
                .filter(entry -> entry.recordId().equals(id.toString())).findFirst().orElseThrow();
        assertEquals(result, imported);
    }

    @Test void loadingCodeStartsFreshIsIdempotentAndRejectsAmbiguousOrDamagedBoardsWithoutReplacingCurrent() {
        jdbc.update("UPDATE puzzles SET givens='[1,0,3]' WHERE puzzle_id=(SELECT puzzle_id FROM attempts WHERE attempt_id=?)",
                id.toString());
        jdbc.update("UPDATE attempts SET values_snapshot='[1,0,3]' WHERE attempt_id=?", id.toString());
        String code = current().shareCode();
        send("HINT", null, null);
        var request = new CreateAttemptRequest("code-" + id, null, EDITOR, null, "xy", code);
        var loaded = service.create(request);
        assertEquals(loaded.attemptId(), service.create(request).attemptId());
        assertArrayEquals(new int[]{1, 0, 3}, loaded.values());
        assertEquals(code, loaded.shareCode());
        assertEquals("XY", loaded.playerTag());
        assertEquals("READY", loaded.status());
        assertFalse(loaded.progress().assisted());
        assertEquals(0, loaded.progress().elapsedMillis());
        assertFalse(loaded.progress().canUndo());
        assertArrayEquals(new int[3], loaded.progress().notes());
        String ambiguous = PuzzleCode.encode(new com.apogames.tiwanaku.engine.PuzzleDefinition(
                3, 1, new int[]{0, 0, 0}, new int[]{0, 0, 3}), null, json);
        for (String invalid : new String[]{code + "x", ambiguous}) {
            assertThrows(ApiException.class, () -> service.create(
                    new CreateAttemptRequest(UUID.randomUUID().toString(), null, EDITOR, null, "", invalid)));
        }
        assertEquals(loaded.attemptId(), jdbc.queryForObject(
                "SELECT attempt_id FROM current_game WHERE singleton_id=1", String.class));
        assertThrows(ApiException.class, () -> service.create(
                new CreateAttemptRequest("mixed-" + id, null, EDITOR, id, "", code)));
    }

    @Test
    void hintSkipsFilledAndNotedCellsAndRemainsFixedThroughUndoRedoAndCheckpointRestore() {
        jdbc.update("""
                UPDATE puzzles SET columns_count=6, region_ids='[0,0,0,0,0,0]',
                givens='[0,0,0,0,0,6]', solution='[1,2,3,4,5,6]'
                WHERE puzzle_id=(SELECT puzzle_id FROM attempts WHERE attempt_id=?)
                """, id.toString());
        jdbc.update("UPDATE attempts SET values_snapshot='[0,0,0,0,0,6]' WHERE attempt_id=?", id.toString());
        send("SET_VALUE", 0, 2);
        send("TOGGLE_NOTE", 1, 1);
        service.saveWheelNotes(id, new SavedGameController.WheelNotesRequest(EDITOR, new int[]{0, 0, 1, 0, 1, 0}));
        send("CHECKPOINT", null, null);
        AttemptCommand hint = new AttemptCommand("one-hint", current().revision(), EDITOR,
                AttemptCommand.CommandType.HINT, null, null);
        AttemptSnapshot revealed = service.command(id, hint);
        assertArrayEquals(new int[]{2, 0, 0, 4, 0, 6}, revealed.values());
        assertArrayEquals(new int[]{3}, revealed.progress().hintedCells());
        assertTrue(revealed.progress().assisted());
        assertEquals(1, service.command(id, hint).progress().reveals());
        assertThrows(ApiException.class, () -> send("SET_VALUE", 3, 0));
        assertThrows(ApiException.class, () -> send("TOGGLE_NOTE", 3, 1));
        assertThrows(ApiException.class, () -> service.saveWheelNotes(id,
                new SavedGameController.WheelNotesRequest(EDITOR, new int[]{0, 0, 1, 1, 1, 0})));
        assertEquals(4, send("UNDO", null, null).values()[3]);
        assertEquals(4, send("REDO", null, null).values()[3]);
        assertEquals(4, send("RESTORE_CHECKPOINT", null, null).values()[3]);
        assertEquals(4, current().values()[3]);
        assertEquals(0, current().givens()[3]);
        assertEquals(1, current().progress().reveals());
        service.saveGame(id, new SavedGameController.SaveRequest(EDITOR, current().revision(), "ABC"));
        AttemptSnapshot loaded = service.loadGame(id.toString(),
                new SavedGameController.LoadRequest(UUID.randomUUID().toString(), EDITOR));
        assertTrue(loaded.progress().assisted());
        assertArrayEquals(new int[]{3}, loaded.progress().hintedCells());
        assertEquals(4, loaded.values()[3]);
    }

    @Test
    void hintRejectsBoardsWithoutCompletelyEmptyCellsWithoutMarkingThemAssisted() {
        send("TOGGLE_NOTE", 0, 1);
        send("TOGGLE_NOTE", 1, 2);
        assertThrows(ApiException.class, () -> send("HINT", null, null));
        assertFalse(current().progress().assisted());
        assertEquals(0, current().progress().reveals());
        assertFalse(current().progress().started());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"UNDO", "CHECK_SOLUTION", "HINT"})
    void assistanceIsPermanentForEarlierSavesLoadedCopiesResultsAndLeaderboard(String action) {
        assertFalse(current().progress().assisted());
        jdbc.update("UPDATE attempts SET game_id=? WHERE attempt_id=?", id.toString(), id.toString());
        service.saveGame(id, new SavedGameController.SaveRequest(EDITOR, current().revision(), "ABC"));
        if (action.equals("UNDO")) send("SET_VALUE", 0, 2);
        assertTrue(send(action, null, null).progress().assisted());
        assertTrue(service.savedGames().stream().filter(save -> save.id().equals(id.toString())).findFirst().orElseThrow().assisted());
        AttemptSnapshot loaded = service.loadGame(id.toString(),
                new SavedGameController.LoadRequest(UUID.randomUUID().toString(), EDITOR));
        assertTrue(loaded.progress().assisted());
        assertArrayEquals(new int[]{0, 0, 3}, loaded.values());
        UUID copy = UUID.fromString(loaded.attemptId());
        service.command(copy, new AttemptCommand("resume-assisted", loaded.revision(), EDITOR,
                AttemptCommand.CommandType.RESUME, null, null));
        service.command(copy, new AttemptCommand("first-assisted", service.get(copy, EDITOR).revision(), EDITOR,
                AttemptCommand.CommandType.SET_VALUE, 0, 1));
        AttemptSnapshot completed = service.command(copy, new AttemptCommand("finish-assisted",
                service.get(copy, EDITOR).revision(), EDITOR, AttemptCommand.CommandType.SET_VALUE, 1, 2));
        assertTrue(completed.progress().assisted());
        assertTrue(service.result(copy).progress().assisted());
        assertTrue(history.history("", "", "", "assisted", "date-desc").entries().stream()
                .anyMatch(entry -> entry.recordId().equals(copy.toString()) && entry.assisted()));
        assertFalse(history.history("", "", "", "unassisted", "date-desc").entries().stream()
                .anyMatch(entry -> entry.recordId().equals(copy.toString())));
        service.deleteGame(id.toString());
        assertTrue(service.get(id, EDITOR).progress().assisted());
    }

    @Test
    void hintCanCompleteThePuzzleAndPersistItsAssistedResult() {
        send("SET_VALUE", 0, 1);
        AttemptSnapshot completed = send("HINT", null, null);
        assertEquals("COMPLETED", completed.status());
        assertArrayEquals(new int[]{1, 2, 3}, completed.values());
        assertArrayEquals(new int[]{1}, service.result(id).progress().hintedCells());
        assertTrue(service.result(id).progress().assisted());
    }

    @Test
    void manualSaveIsUpdatedPerGameAndSurvivesLoadingAndCompletion() {
        jdbc.update("UPDATE attempts SET game_id=?, player_tag='ABC' WHERE attempt_id=?", id.toString(), id.toString());
        jdbc.update("UPDATE current_game SET attempt_id=? WHERE singleton_id=1", id.toString());
        send("TOGGLE_NOTE", 1, 2);
        send("SET_VALUE", 0, 1);
        service.saveWheelNotes(id, new SavedGameController.WheelNotesRequest(EDITOR, new int[]{0, 2, 0}));
        service.saveGame(id, new SavedGameController.SaveRequest(EDITOR, current().revision(), "abc"));
        assertTrue(service.savedGames().stream().anyMatch(save -> save.id().equals(id.toString()) && save.playerTag().equals("ABC")));
        var request = new SavedGameController.LoadRequest(UUID.randomUUID().toString(), EDITOR);
        AttemptSnapshot loaded = service.loadGame(id.toString(), request);
        assertEquals(loaded.attemptId(), service.loadGame(id.toString(), request).attemptId());
        assertEquals("SUSPENDED", loaded.status());
        assertArrayEquals(new int[]{1, 0, 3}, loaded.values());
        assertArrayEquals(new int[]{0, 2, 0}, loaded.progress().notes());
        assertArrayEquals(new int[]{0, 2, 0}, loaded.wheelNotes());
        UUID loadedId = UUID.fromString(loaded.attemptId());
        service.command(loadedId, new AttemptCommand("resume-save", loaded.revision(), EDITOR,
                AttemptCommand.CommandType.RESUME, null, null));
        AttemptSnapshot finished = service.command(loadedId, new AttemptCommand("finish-save",
                service.get(loadedId, EDITOR).revision(), EDITOR, AttemptCommand.CommandType.SET_VALUE, 1, 2));
        assertEquals("COMPLETED", finished.status());
        assertEquals("ABC", service.result(loadedId).playerTag());
        assertFalse(service.savedGames().stream().anyMatch(AttemptService.SavedGame::current));
        assertTrue(service.savedGames().stream().anyMatch(save -> save.id().equals(id.toString())));
        service.deleteGame(id.toString());
        assertFalse(service.savedGames().stream().anyMatch(save -> save.id().equals(id.toString())));
    }

    @Test
    void manualSaveRejectsStaleRevisionAndOverwritesSameGame() {
        jdbc.update("UPDATE attempts SET game_id=? WHERE attempt_id=?", id.toString(), id.toString());
        long revision = current().revision();
        send("SET_VALUE", 0, 1);
        assertThrows(ApiException.class, () -> service.saveGame(id,
                new SavedGameController.SaveRequest(EDITOR, revision, "ABC")));
        service.saveGame(id, new SavedGameController.SaveRequest(EDITOR, current().revision(), "ABC"));
        send("UNDO", null, null);
        service.saveGame(id, new SavedGameController.SaveRequest(EDITOR, current().revision(), "DEF"));
        assertEquals(1, service.savedGames().stream().filter(save -> save.id().equals(id.toString())).count());
        var loaded = service.loadGame(id.toString(), new SavedGameController.LoadRequest(UUID.randomUUID().toString(), EDITOR));
        assertArrayEquals(new int[]{0, 0, 3}, loaded.values());
        assertEquals("DEF", loaded.playerTag());
    }

    @Test
    void loadingCurrentPreservesLatestProgressAndDeletingItDoesNotDeleteManualSave() {
        jdbc.update("UPDATE attempts SET game_id=?, player_tag='ABC' WHERE attempt_id=?", id.toString(), id.toString());
        jdbc.update("UPDATE current_game SET attempt_id=? WHERE singleton_id=1", id.toString());
        service.saveGame(id, new SavedGameController.SaveRequest(EDITOR, current().revision(), "ABC"));
        send("SET_VALUE", 0, 1);
        service.saveWheelNotes(id, new SavedGameController.WheelNotesRequest(EDITOR, new int[]{0, 2, 0}));
        AttemptSnapshot loaded = service.loadGame("current",
                new SavedGameController.LoadRequest(UUID.randomUUID().toString(), EDITOR));
        assertArrayEquals(new int[]{1, 0, 3}, loaded.values());
        assertArrayEquals(new int[]{0, 2, 0}, loaded.wheelNotes());
        service.deleteGame("current");
        assertFalse(service.savedGames().stream().anyMatch(AttemptService.SavedGame::current));
        assertTrue(service.savedGames().stream().anyMatch(save -> save.id().equals(id.toString())));
    }

    @Test
    void crashLossIsOnlyUnacknowledgedActiveTimeAndStartupInvalidatesLeases() {
        send("SET_VALUE", 0, 1);
        clock.advance(5_000);
        timed("HEARTBEAT", 1, 5_000);
        clock.advance(4_000);
        clock.process = "restarted-process";
        service.invalidatePreviousProcessLeases();
        clock.advance(3600_000);
        AttemptSnapshot restored = current();
        assertEquals("SUSPENDED", restored.status());
        assertEquals(5_000, restored.progress().elapsedMillis());
        assertEquals(4_000, 9_000 - restored.progress().elapsedMillis());
        send("RESUME", null, null);
        clock.advance(2_000);
        assertEquals(7_000, timed("HEARTBEAT", 1, 7_000).progress().elapsedMillis());
    }

    @Test
    void boundedHistoryAndContinuousAssistanceSurviveReloadWithoutRollingBackCounters() {
        send("SHOW_CONFLICTS", null, 1);
        send("SHOW_CONFLICTS", null, 0);
        for (int i = 0; i < 110; i++) send("TOGGLE_NOTE", 0, 1);
        for (int i = 0; i < 100; i++) send("UNDO", null, null);
        assertThrows(ApiException.class, () -> send("UNDO", null, null));
        AttemptSnapshot saved = current();
        assertTrue(saved.progress().continuousConflictsUsed());
        assertFalse(saved.progress().showConflicts());
        assertFalse(saved.progress().started());
        assertThrows(ApiException.class, () -> timed("HEARTBEAT", 1, 0));
    }

    @Test
    void notesHelpAndUnstartedResumeDoNotStartTiming() {
        AttemptSnapshot notes = send("TOGGLE_NOTE", 0, 2);
        assertEquals(2, notes.progress().notes()[0]);
        assertFalse(notes.progress().started());
        assertEquals(0, notes.moveCount());
        send("CANDIDATES", 0, null);
        send("EXPLAIN", null, null);
        send("PAUSE", null, null);
        clock.advance(60_000);
        AttemptSnapshot resumed = send("RESUME", null, null);
        assertEquals("READY", resumed.status());
        assertEquals(0, resumed.progress().elapsedMillis());
        assertEquals(1, resumed.progress().candidateRequests());
        assertEquals(1, resumed.progress().explanationRequests());
    }

    @Test
    void undoRedoAndCheckpointRestoreOnlyBoardAndNotesNotCountersOrTime() {
        send("SET_VALUE", 0, 2);
        timed("HEARTBEAT", 1, 0);
        send("CHECKPOINT", null, null);
        clock.advance(4_000);
        timed("HEARTBEAT", 2, 4_000);
        send("SET_VALUE", 0, 1);
        send("TOGGLE_NOTE", 1, 2);
        AttemptSnapshot restored = send("RESTORE_CHECKPOINT", null, null);
        assertArrayEquals(new int[]{2, 0, 3}, restored.values());
        assertArrayEquals(new int[]{0, 0, 0}, restored.progress().notes());
        assertEquals(2, restored.moveCount());
        assertEquals(4_000, restored.progress().elapsedMillis());
        AttemptSnapshot undone = send("UNDO", null, null);
        assertArrayEquals(new int[]{1, 0, 3}, undone.values());
        assertEquals(2, undone.progress().notes()[1]);
        assertEquals(2, undone.moveCount());
        assertArrayEquals(restored.values(), send("REDO", null, null).values());
    }

    @Test
    void conflictingAndCanonicalWrongEntriesAreDistinctAndGivensAreImmutable() {
        AttemptSnapshot wrong = send("SET_VALUE", 0, 3);
        assertEquals("PLAYING", wrong.status());
        assertNull(wrong.progress().wrongEntryCount());
        assertArrayEquals(new int[0], wrong.progress().conflicts());
        AttemptSnapshot checked = send("CHECK", null, null);
        assertArrayEquals(new int[]{0, 2}, checked.progress().conflicts());
        assertThrows(ApiException.class, () -> send("SET_VALUE", 2, 1));
        assertThrows(ApiException.class, () -> send("SET_VALUE", 0, 4));
        assertThrows(ApiException.class, () -> send("TOGGLE_NOTE", 0, 1));
        send("SET_VALUE", 0, 0);
        assertThrows(ApiException.class, () -> send("TOGGLE_NOTE", 0, 4));
        assertEquals(1, current().moveCount());
    }

    @Test
    void solutionCheckFlagsOnlyWrongFilledCellsWithoutRevealingOrChangingTheBoard() {
        AttemptSnapshot empty = send("CHECK_SOLUTION", null, null);
        assertArrayEquals(new int[0], empty.progress().conflicts());
        assertFalse(empty.progress().started());
        assertFalse(empty.progress().canUndo());

        send("SET_VALUE", 0, 2);
        assertArrayEquals(new int[0], send("CHECK", null, null).progress().conflicts());
        AttemptSnapshot checked = send("CHECK_SOLUTION", null, null);
        assertArrayEquals(new int[]{0}, checked.progress().conflicts());
        assertArrayEquals(new int[]{2, 0, 3}, checked.values());
        assertArrayEquals(new int[0], checked.progress().candidates());
        assertNull(checked.progress().wrongEntryCount());
        assertEquals(0, checked.progress().reveals());
        assertEquals(1, checked.moveCount());
        assertEquals(0, checked.progress().totalClicks());
        assertArrayEquals(checked.progress().conflicts(), current().progress().conflicts());

        send("SET_VALUE", 0, 1);
        assertArrayEquals(new int[0], current().progress().conflicts());
        assertEquals("", current().progress().helpMessage());
        AttemptSnapshot correct = send("CHECK_SOLUTION", null, null);
        assertArrayEquals(new int[0], correct.progress().conflicts());
        assertArrayEquals(new int[]{1, 0, 3}, correct.values());
        assertTrue(correct.progress().helpMessage().startsWith("All entered values are correct."));
    }

    @Test
    void solutionCheckOverridesDuplicateDisplayEvenOnAFullIncorrectBoard() {
        send("SHOW_CONFLICTS", null, 1);
        send("SET_VALUE", 0, 3);
        send("SET_VALUE", 1, 2);
        assertArrayEquals(new int[]{0, 2}, current().progress().conflicts());
        AttemptSnapshot checked = send("CHECK_SOLUTION", null, null);
        assertArrayEquals(new int[]{0}, checked.progress().conflicts());
        assertArrayEquals(new int[]{3, 2, 3}, checked.values());
        assertEquals("PLAYING", checked.status());
        assertTrue(checked.progress().showConflicts());
        assertArrayEquals(new int[]{0, 2}, send("CHECK", null, null).progress().conflicts());
    }

    @Test
    void undoAndRedoGroupSuccessiveCellValuesAndPreserveClicksAndTime() {
        send("CYCLE_VALUE", 0, 1);
        send("CYCLE_VALUE", 0, 1);
        send("CYCLE_VALUE", 0, 1);
        send("CYCLE_VALUE", 1, 1);
        clock.advance(4_000);
        timed("HEARTBEAT", 1, 4_000);
        AttemptSnapshot undone = send("UNDO", null, null);
        assertArrayEquals(new int[]{3, 0, 3}, undone.values());
        assertEquals(4, undone.progress().totalClicks());
        assertEquals(2, undone.moveCount());
        assertEquals(4_000, undone.progress().elapsedMillis());
        assertArrayEquals(new int[]{0, 0, 3}, send("UNDO", null, null).values());
        AttemptSnapshot redone = send("REDO", null, null);
        assertArrayEquals(new int[]{3, 0, 3}, redone.values());
        assertEquals(4, redone.progress().totalClicks());
        assertEquals(4_000, redone.progress().elapsedMillis());
        AttemptSnapshot next = send("CYCLE_VALUE", 0, -1);
        assertFalse(next.progress().canRedo());
        assertEquals(5, next.progress().totalClicks());
        assertArrayEquals(new int[]{3, 0, 3}, send("UNDO", null, null).values());
    }

    @Test
    void returningToACellStartsANewGroupAndGroupingSurvivesSavedProgressReload() {
        send("SET_VALUE", 0, 1);
        send("SET_VALUE", 0, 2);
        send("SET_VALUE", 0, 3);
        send("SET_VALUE", 1, 1);
        send("SET_VALUE", 0, 1);
        assertArrayEquals(new int[]{3, 1, 3}, send("UNDO", null, null).values());
        assertArrayEquals(new int[]{3, 0, 3}, send("UNDO", null, null).values());
        assertArrayEquals(new int[]{0, 0, 3}, send("UNDO", null, null).values());
        assertFalse(current().progress().canUndo());
    }

    @Test
    void cycleWrapsBothDirectionsAndCountsOnlyChangedNonzeroEntries() {
        assertEquals(3, send("CYCLE_VALUE", 0, -1).values()[0]);
        assertEquals(0, send("CYCLE_VALUE", 0, 1).values()[0]);
        assertEquals(1, send("CYCLE_VALUE", 0, 1).values()[0]);
        assertEquals(1, current().moveCount());
        send("SET_VALUE", 0, 1);
        assertEquals(1, current().moveCount());
    }

    @Test
    void clickCyclingCountsOneEntryPerCellVisitJudgedOnTheValueWhereThePlayerStops() {
        send("CYCLE_VALUE", 0, 1);
        send("CYCLE_VALUE", 0, 1);
        send("CHECKPOINT", null, null);
        send("CYCLE_VALUE", 0, -1);
        send("CYCLE_VALUE", 1, 1);
        AttemptSnapshot completed = send("CYCLE_VALUE", 1, 1);
        assertEquals("COMPLETED", completed.status());
        assertEquals(3, completed.progress().valueEntryCount());
        assertEquals(1, completed.progress().wrongEntryCount());
    }

    @Test
    void legacyClickAccuracyUsesTheCheapestDirectionAndCountsWastedClueClicks() {
        assertEquals(100, current().progress().legacyAccuracy());
        AttemptSnapshot fromMaximum = send("CYCLE_VALUE", 0, -1);
        assertEquals(3, fromMaximum.values()[0]);
        assertEquals(1, fromMaximum.progress().totalClicks());
        assertEquals(0, fromMaximum.progress().totalMissClicks());
        assertEquals(100, fromMaximum.progress().legacyAccuracy());

        AttemptSnapshot cleared = send("CYCLE_VALUE", 0, 1);
        assertEquals(0, cleared.values()[0]);
        assertEquals(2, cleared.progress().totalClicks());
        assertEquals(2, cleared.progress().totalMissClicks());
        assertEquals(0, cleared.progress().legacyAccuracy());

        AttemptSnapshot clueClick = send("CYCLE_VALUE", 2, -1);
        assertEquals(3, clueClick.values()[2]);
        assertEquals(3, clueClick.progress().totalClicks());
        assertEquals(3, clueClick.progress().totalMissClicks());
        assertEquals(0, clueClick.progress().legacyAccuracy());
    }

    @Test
    void clickAccuracyIsSavedInHistoryWhenTheMouseCycleCompletesThePuzzle() {
        send("CYCLE_VALUE", 0, 1);
        send("CYCLE_VALUE", 1, -1);
        AttemptSnapshot completed = send("CYCLE_VALUE", 1, -1);

        assertEquals("COMPLETED", completed.status());
        assertEquals(3, completed.progress().totalClicks());
        assertEquals(0, completed.progress().totalMissClicks());
        assertEquals(100, completed.progress().legacyAccuracy());
        assertEquals("legacy-clicks-v1", jdbc.queryForObject(
                "SELECT scoring_version FROM history_entries WHERE record_id=?",
                String.class, id.toString()));
        assertEquals(100, jdbc.queryForObject(
                "SELECT legacy_accuracy FROM history_entries WHERE record_id=?",
                Integer.class, id.toString()));
        assertEquals(3L, jdbc.queryForObject(
                "SELECT total_clicks FROM history_entries WHERE record_id=?",
                Long.class, id.toString()));
        assertEquals(0L, jdbc.queryForObject(
                "SELECT total_miss_clicks FROM history_entries WHERE record_id=?",
                Long.class, id.toString()));
    }

    @Test
    void directValueEntryDoesNotClaimLegacyClickAccuracy() {
        AttemptSnapshot direct = send("SET_VALUE", 0, 1);

        assertNull(direct.progress().legacyAccuracy());
        assertTrue(direct.progress().directValueEntryUsed());
    }

    @Test
    void timerHeartbeatIsMonotonicBoundedIdempotentAndDoesNotAdvanceGameplayRevision() {
        long revision = send("SET_VALUE", 0, 1).revision();
        clock.advance(5_000);
        assertEquals(revision, timed("HEARTBEAT", 1, 5_000).revision());
        assertEquals(5_000, timed("HEARTBEAT", 1, 500).progress().elapsedMillis());
        assertThrows(ApiException.class, () -> timed("HEARTBEAT", 2, 4_000));
        assertThrows(ApiException.class, () -> timed("HEARTBEAT", 2, 6_001));
        assertEquals(6_000, timed("HEARTBEAT", 2, 6_000).progress().elapsedMillis());
        assertEquals(revision, current().revision());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM command_receipts WHERE attempt_id=?", Integer.class, id.toString()));
    }

    @Test
    void pauseClosedTimeAndProcessRestartNeverAccrueWallTime() {
        send("SET_VALUE", 0, 1);
        clock.advance(4_000);
        timed("PAUSE", 1, 4_000);
        for (String type : new String[]{"SET_VALUE", "UNDO", "RESTORE_CHECKPOINT", "CANDIDATES", "CHECK", "CHECK_SOLUTION"}) {
            assertThrows(ApiException.class, () -> send(type, 0, 2), type);
        }
        clock.advance(3600_000);
        assertEquals(4_000, current().progress().elapsedMillis());
        send("RESUME", null, null);
        clock.advance(2_000);
        timed("HEARTBEAT", 1, 6_000);
        clock.advance(16_000);
        assertEquals("PLAYING", current().status());
        assertEquals(6_000, current().progress().elapsedMillis());
        clock.process = "new-process";
        assertEquals("SUSPENDED", current().status());
        assertEquals(6_000, current().progress().elapsedMillis());
    }

    @Test
    void delayedOwnerHeartbeatCountsBackgroundTimeWithoutPausingOrChangingRevision() {
        long revision = send("SET_VALUE", 0, 1).revision();
        clock.advance(300_000);
        // A read from another tab must not pause the background editor.
        assertEquals("PLAYING", service.get(id, "observer-editor").status());
        var heartbeat = new AttemptCommand(UUID.randomUUID().toString(), revision, EDITOR,
                AttemptCommand.CommandType.HEARTBEAT, null, null, 1L, 300_000L);
        var continued = service.command(id, heartbeat);
        assertEquals("PLAYING", continued.status());
        assertEquals(revision, continued.revision());
        assertEquals(300_000, continued.progress().elapsedMillis());
        assertEquals(revision + 1, send("SET_VALUE", 0, 2).revision());
        var takeover = service.command(id, new AttemptCommand(UUID.randomUUID().toString(), current().revision(),
                "new-editor-session", AttemptCommand.CommandType.TAKEOVER, null, null));
        assertEquals("SUSPENDED", takeover.status());
        assertThrows(ApiException.class, () -> service.command(id, new AttemptCommand(UUID.randomUUID().toString(),
                takeover.revision(), EDITOR, AttemptCommand.CommandType.HEARTBEAT, null, null, 2L, 300_000L)));
    }

    @Test
    void simultaneousRetriesOfTheFinalMoveCommitOneResult() throws Exception {
        send("SET_VALUE", 0, 1);
        AttemptCommand finalMove = new AttemptCommand("concurrent-final-move", current().revision(), EDITOR,
                AttemptCommand.CommandType.SET_VALUE, 1, 2);
        try (var executor = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> service.command(id, finalMove));
            var second = executor.submit(() -> service.command(id, finalMove));
            assertEquals("COMPLETED", first.get().status());
            assertEquals("COMPLETED", second.get().status());
        }
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM results WHERE attempt_id=?", Integer.class, id.toString()));
        assertEquals(2, current().moveCount());
    }

    @Test
    void completionAndLostResponseRetryPersistExactlyOneImmutableResult() {
        send("SET_VALUE", 0, 2);
        send("SET_VALUE", 0, 1);
        clock.advance(5_000);
        AttemptCommand finalMove = new AttemptCommand("lost-response-command", current().revision(), EDITOR,
                AttemptCommand.CommandType.SET_VALUE, 1, 2, 1L, 5_000L);
        service.command(id, finalMove);
        AttemptSnapshot retried = service.command(id, finalMove);
        assertEquals("COMPLETED", retried.status());
        assertEquals(5_000, retried.progress().elapsedMillis());
        assertEquals(1, retried.progress().wrongEntryCount());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM results WHERE attempt_id=?", Integer.class, id.toString()));
        ResultSnapshot result = service.result(id);
        assertEquals(id.toString(), result.resultId());
        assertEquals(3, result.moveCount());
        assertEquals(5_000, result.progress().elapsedMillis());
        for (String type : new String[]{"UNDO", "PAUSE", "TOGGLE_NOTE", "CHECK", "CHECK_SOLUTION", "REVEAL", "HEARTBEAT"}) {
            assertThrows(ApiException.class, () -> send(type, 0, 1), type);
        }
    }

    @Test
    void restartCreatesAnIdempotentReplayWithoutChangingTheOriginal() {
        send("SET_VALUE", 0, 1);
        send("CHECKPOINT", null, null);
        CreateAttemptRequest restart = new CreateAttemptRequest("restart-" + id, null, EDITOR, id);
        AttemptSnapshot replay = service.create(restart);
        assertEquals(replay.attemptId(), service.create(restart).attemptId());
        assertEquals(current().puzzleId(), replay.puzzleId());
        assertNotEquals(id.toString(), replay.attemptId());
        assertTrue(replay.progress().replay());
        assertFalse(replay.progress().hasCheckpoint());
        assertFalse(replay.progress().canUndo());
        assertArrayEquals(new int[]{0, 0, 3}, replay.values());
        assertEquals(0, replay.progress().elapsedMillis());
        assertArrayEquals(new int[]{1, 0, 3}, current().values());
    }

    @Test
    void takeoverSuspendsAndRequiresExplicitResumeAndRejectsOldEditor() {
        send("SET_VALUE", 0, 1);
        String other = "different-editor-session";
        AttemptSnapshot taken = service.command(id, new AttemptCommand("take-" + id, current().revision(), other,
                AttemptCommand.CommandType.TAKEOVER, null, null));
        assertEquals("SUSPENDED", taken.status());
        assertThrows(ApiException.class, () -> send("SET_VALUE", 1, 2));
        assertThrows(ApiException.class, () -> service.command(id, new AttemptCommand("other-move", taken.revision(), other,
                AttemptCommand.CommandType.SET_VALUE, 1, 2)));
    }

    @Test
    void helpDistinguishesManualNotesCandidatesExplanationAndReveal() {
        send("TOGGLE_NOTE", 0, 3);
        AttemptSnapshot help = send("CANDIDATES", 0, null);
        assertArrayEquals(new int[]{1, 2}, help.progress().candidates());
        assertEquals(4, help.progress().notes()[0]);
        assertEquals(1, help.progress().candidateRequests());
        assertTrue(send("EXPLAIN", null, null).progress().helpMessage().contains("No obvious cell"));
        AttemptSnapshot revealed = send("REVEAL", 0, null);
        assertEquals(1, revealed.values()[0]);
        assertEquals(1, revealed.progress().reveals());
        AttemptSnapshot obvious = send("EXPLAIN", null, null);
        assertEquals(1, obvious.progress().obviousCell());
        assertTrue(obvious.progress().helpMessage().contains("must be 2"));
        assertTrue(obvious.progress().assisted());
        AttemptSnapshot next = send("CYCLE_VALUE", 1, 1);
        assertNull(next.progress().obviousCell());
        assertEquals("", next.progress().helpMessage());
    }

    @Test
    void obviousShowsIncorrectEntriesLikeVerifyInsteadOfDeducingFromThem() {
        send("SET_VALUE", 0, 2);
        AttemptSnapshot obvious = send("EXPLAIN", null, null);
        assertArrayEquals(new int[]{0}, obvious.progress().conflicts());
        assertNull(obvious.progress().obviousCell());
        assertTrue(obvious.progress().helpMessage().contains("incorrect"));
        assertTrue(obvious.progress().assisted());
    }

    @Test
    void obviousFindsRegionHiddenSinglesWithAnExplanation() {
        var puzzle = new com.apogames.tiwanaku.engine.PuzzleDefinition(3, 2,
                new int[]{0, 0, 0, 1, 1, 2}, new int[]{0, 0, 0, 1, 0, 0});
        var found = GameProgress.obviousCells(puzzle, new int[]{0, 0, 0, 1, 0, 0});
        var hidden = found.stream().filter(item -> item.cell() == 2).findFirst().orElseThrow();
        assertTrue(hidden.explanation().contains("must be 1"));
        assertTrue(hidden.explanation().contains("still needs a 1"));
        assertTrue(found.stream().noneMatch(item -> item.cell() == 0 || item.cell() == 1));
    }
}
