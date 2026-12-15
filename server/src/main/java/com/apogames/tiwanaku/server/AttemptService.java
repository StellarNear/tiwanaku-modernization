package com.apogames.tiwanaku.server;

import com.apogames.tiwanaku.engine.BoardRules;
import com.apogames.tiwanaku.engine.CancellationToken;
import com.apogames.tiwanaku.engine.ExactCoverSolver;
import com.apogames.tiwanaku.engine.GeneratedPuzzle;
import com.apogames.tiwanaku.engine.PuzzleDefinition;
import com.apogames.tiwanaku.engine.SolverOptions;
import com.apogames.tiwanaku.engine.TileShape;
import com.apogames.tiwanaku.engine.UniquenessStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public final class AttemptService {
    private static final long EDITOR_LEASE_SECONDS = 15;
    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger(AttemptService.class);
    private static final String RANKED_UNFINISHED = """
            WITH ranked AS (
                SELECT a.*, COALESCE(a.game_id,a.attempt_id) AS game_identity,
                    MAX(a.move_count) OVER (PARTITION BY COALESCE(a.game_id,a.attempt_id)) AS game_moves,
                    ROW_NUMBER() OVER (PARTITION BY COALESCE(a.game_id,a.attempt_id)
                        ORDER BY CASE WHEN c.attempt_id IS NOT NULL THEN 0 ELSE 1 END,
                                 a.updated_at DESC,a.attempt_id DESC) AS latest
                FROM attempts a LEFT JOIN current_game c ON c.attempt_id=a.attempt_id
                LEFT JOIN (
                    SELECT DISTINCT COALESCE(game_id,attempt_id) AS game_identity
                    FROM attempts WHERE status='COMPLETED'
                ) completed ON completed.game_identity=COALESCE(a.game_id,a.attempt_id)
                WHERE completed.game_identity IS NULL
            )
            """;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final GenerationJobService jobs;
    private final StoreJson store;
    private final GameplayClock clock;

    public AttemptService(
            JdbcTemplate jdbc,
            TransactionTemplate transactions,
            GenerationJobService jobs,
            ObjectMapper objectMapper,
            GameplayClock clock) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.jobs = jobs;
        this.store = new StoreJson(objectMapper);
        this.clock = clock;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void invalidatePreviousProcessLeases() {
        jdbc.update("""
                UPDATE attempts SET editor_lease_expires_at = ?,
                    revision = revision + CASE WHEN status = 'PLAYING' THEN 1 ELSE 0 END,
                    status = CASE WHEN status = 'PLAYING' THEN 'SUSPENDED' ELSE status END
                WHERE status <> 'COMPLETED'
                """, Timestamp.from(clock.now()));
        cleanupUnfinishedGames();
    }

    public synchronized AttemptSnapshot create(CreateAttemptRequest request) {
        String payloadHash = hash(request);
        Map<String, Object> existing = queryOptional(
                "SELECT payload_hash, attempt_id FROM creation_receipts WHERE request_id = ?",
                request.requestId());
        if (existing != null) {
            if (!payloadHash.equals(existing.get("PAYLOAD_HASH"))) {
                throw ApiException.conflict("The request ID was already used with a different payload");
            }
            return load(UUID.fromString((String) existing.get("ATTEMPT_ID")));
        }

        int sources = (request.generationJobId() == null ? 0 : 1)
                + (request.restartAttemptId() == null ? 0 : 1) + (request.shareCode() == null ? 0 : 1);
        if (sources != 1) {
            throw ApiException.badRequest("Choose exactly one generation job, restart or puzzle code");
        }
        AttemptSnapshot original = request.restartAttemptId() == null ? null : load(request.restartAttemptId());
        PuzzleCode.Board shared = request.shareCode() == null ? null : PuzzleCode.decode(request.shareCode(), store);
        GeneratedPuzzle generated = request.generationJobId() == null ? null : jobs.result(request.generationJobId());
        UUID attemptId = UUID.randomUUID();
        UUID puzzleId = original == null ? UUID.randomUUID() : UUID.fromString(original.puzzleId());
        PuzzleDefinition puzzle = shared != null ? shared.definition()
                : original == null ? generated.puzzle() : loadPuzzle(original.puzzleId()).definition();
        int[] solution;
        if (shared != null) {
            // The node budget is the real bound; the generous deadline keeps slow tablets from rejecting valid codes.
            var solved = new ExactCoverSolver().solve(puzzle,
                    new SolverOptions(4_000_000, Duration.ofSeconds(30), 0, new CancellationToken()));
            if (solved.status() != UniquenessStatus.PROVEN_UNIQUE)
                throw ApiException.badRequest("Puzzle code must have one verified solution; invalid board or verification budget exceeded");
            solution = solved.solutions().getFirst();
        } else solution = generated == null ? null : generated.solution();
        HistoryEntry.PuzzleSettings settings = shared != null ? shared.settings()
                : generated == null ? null : jobs.settings(request.generationJobId());
        int[] values = puzzle.givens();
        Instant leaseExpiresAt = clock.now().plusSeconds(EDITOR_LEASE_SECONDS);
        GameProgress progress = GameProgress.initial(values.length, original != null);

        return transactions.execute(status -> {
            if (original == null) jdbc.update(
                    """
                    INSERT INTO puzzles (puzzle_id, columns_count, rows_count, region_ids, givens, solution, generation_json)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """,
                    puzzleId.toString(),
                    puzzle.columns(),
                    puzzle.rows(),
                    json(puzzle.regionIds()),
                    json(puzzle.givens()),
                    json(solution),
                    settings == null ? null : json(settings));
            jdbc.update(
                    """
                    INSERT INTO attempts
                      (attempt_id, puzzle_id, values_snapshot, status, revision, editor_session_id,
                       editor_lease_expires_at, move_count, progress_json)
                    VALUES (?, ?, ?, 'READY', 0, ?, ?, 0, ?)
                    """,
                    attemptId.toString(),
                    puzzleId.toString(),
                    json(values),
                    request.editorSessionId(),
                    Timestamp.from(leaseExpiresAt),
                    json(progress));
            String playerTag = request.playerTag() == null
                    ? jdbc.queryForObject("SELECT settings_json FROM local_settings WHERE singleton_id=1",
                            (rs, row) -> fromJson(rs.getString(1), LocalSettings.class).playerTag())
                    : request.playerTag().toUpperCase(java.util.Locale.ROOT);
            jdbc.update("UPDATE attempts SET game_id=?, player_tag=? WHERE attempt_id=?",
                    attemptId.toString(), playerTag, attemptId.toString());
            jdbc.update("UPDATE current_game SET attempt_id=? WHERE singleton_id=1", attemptId.toString());
            jdbc.update(
                    """
                    INSERT INTO creation_receipts (request_id, payload_hash, attempt_id)
                    VALUES (?, ?, ?)
                    """,
                    request.requestId(),
                    payloadHash,
                    attemptId.toString());
            return load(attemptId);
        });
    }

    public AttemptSnapshot get(UUID attemptId, String editorSessionId) {
        return transactions.execute(status -> {
            Map<String, Object> row = lockAttempt(attemptId);
            suspendStaleTimer(attemptId, row);
            if (row.get("EDITOR_SESSION_ID").equals(editorSessionId)) {
                refreshLease(attemptId, editorSessionId);
            }
            return load(attemptId);
        });
    }

    public AttemptSnapshot command(UUID attemptId, AttemptCommand command) {
        String payloadHash = hash(command);
        return transactions.execute(status -> {
            Map<String, Object> attempt = lockAttempt(attemptId);
            suspendStaleTimer(attemptId, attempt);
            Map<String, Object> receipt = queryOptional(
                    """
                    SELECT payload_hash, response_json
                    FROM command_receipts
                    WHERE attempt_id = ? AND command_id = ?
                    """,
                    attemptId.toString(),
                    command.commandId());
            if (receipt != null) {
                if (!payloadHash.equals(receipt.get("PAYLOAD_HASH"))) {
                    throw ApiException.conflict("The command ID was already used with a different payload");
                }
                AttemptSnapshot current = load(attemptId);
                if (!current.editorSessionId().equals(command.editorSessionId())) {
                    throw ApiException.conflict("This tab no longer owns the active editor lease");
                }
                return current;
            }

            String currentEditor = (String) attempt.get("EDITOR_SESSION_ID");
            Instant leaseExpiry = timestamp(attempt.get("EDITOR_LEASE_EXPIRES_AT"));
            if (command.type() != AttemptCommand.CommandType.TAKEOVER
                    && (!currentEditor.equals(command.editorSessionId())
                    || (command.type() != AttemptCommand.CommandType.HEARTBEAT
                        && (leaseExpiry == null || !leaseExpiry.isAfter(clock.now()))))) {
                throw ApiException.conflict("The editor lease expired or belongs to another tab");
            }
            long currentRevision = ((Number) attempt.get("REVISION")).longValue();
            if (command.expectedRevision() != currentRevision) {
                throw ApiException.conflict("The attempt revision changed; reload the latest snapshot");
            }

            PuzzleRow puzzle = loadPuzzle((String) attempt.get("PUZZLE_ID"));
            int[] values = intArray((String) attempt.get("VALUES_SNAPSHOT"));
            GameProgress progress = progress(attempt, values.length);
            String currentStatus = (String) attempt.get("STATUS");
            String nextStatus = currentStatus;
            String nextEditor = currentEditor;
            int moveCount = ((Number) attempt.get("MOVE_COUNT")).intValue();
            boolean changed = false;
            boolean complete = false;

            if ("PLAYING".equals(currentStatus)
                    && command.type() != AttemptCommand.CommandType.TAKEOVER) {
                progress.acceptTime(command.timingSequence(), command.elapsedMillis(), clock);
            } else if (command.type() == AttemptCommand.CommandType.HEARTBEAT) {
                throw ApiException.conflict("Only a playing attempt accepts timing heartbeats");
            }
            if (command.type() == AttemptCommand.CommandType.HEARTBEAT
                    && (command.timingSequence() == null || command.elapsedMillis() == null)) {
                throw ApiException.badRequest("A heartbeat requires a timing sequence and elapsed proposal");
            }

            switch (command.type()) {
                case SET_VALUE, CYCLE_VALUE, TOGGLE_NOTE, UNDO, REDO, CHECKPOINT,
                        RESTORE_CHECKPOINT, CHECK, CHECK_SOLUTION, HINT, SHOW_CONFLICTS, CANDIDATES, EXPLAIN, REVEAL -> {
                    requireMutable(currentStatus);
                    int[] previousValues = values.clone();
                    progress.edit(puzzle.definition(), puzzle.solution(), values,
                            attempt.get("WHEEL_NOTES") == null ? null : intArray(text(attempt.get("WHEEL_NOTES"))), command);
                    if (progress.assisted) {
                        jdbc.update("MERGE INTO assisted_games(game_id) KEY(game_id) VALUES(?)",
                                gameId(attempt));
                    }
                    if (!java.util.Arrays.equals(previousValues, values) && !progress.started) {
                        progress.startTimer(clock);
                    }
                    nextStatus = progress.started ? "PLAYING" : "READY";
                    moveCount = progress.valueEntryCount;
                    changed = true;
                    complete = BoardRules.isValidCompleteBoard(puzzle.definition(), values);
                    if (complete) {
                        nextStatus = "COMPLETED";
                    }
                }
                case PAUSE -> {
                    if ("COMPLETED".equals(currentStatus)) {
                        throw ApiException.conflict("Completed attempts cannot be paused");
                    }
                    nextStatus = "SUSPENDED";
                    changed = !"SUSPENDED".equals(currentStatus);
                    progress.timerProcessId = null;
                }
                case RESUME -> {
                    if (!"SUSPENDED".equals(currentStatus) && !"READY".equals(currentStatus)) {
                        throw ApiException.conflict("Only a ready or suspended attempt can be resumed");
                    }
                    nextStatus = progress.started ? "PLAYING" : "READY";
                    if (progress.started) progress.startTimer(clock);
                    changed = true;
                }
                case TAKEOVER -> {
                    nextEditor = command.editorSessionId();
                    changed = !currentEditor.equals(nextEditor);
                    if (changed && !"COMPLETED".equals(currentStatus)) {
                        nextStatus = "SUSPENDED";
                        progress.timerProcessId = null;
                    }
                }
                case HEARTBEAT -> { }
            }

            long nextRevision = currentRevision + (changed ? 1 : 0);
            Instant nextLeaseExpiry = clock.now().plusSeconds(EDITOR_LEASE_SECONDS);
            jdbc.update(
                    """
                    UPDATE attempts
                    SET values_snapshot = ?, status = ?, revision = ?, editor_session_id = ?,
                        editor_lease_expires_at = ?, move_count = ?, progress_json = ?, updated_at = CURRENT_TIMESTAMP
                    WHERE attempt_id = ?
                    """,
                    json(values),
                    nextStatus,
                    nextRevision,
                    nextEditor,
                    Timestamp.from(nextLeaseExpiry),
                    moveCount,
                    json(progress),
                    attemptId.toString());

            if (complete) {
                jdbc.update(
                        """
                        INSERT INTO results (result_id, attempt_id, values_snapshot, move_count, progress_json)
                        VALUES (?, ?, ?, ?, ?)
                        """,
                        attemptId.toString(),
                        attemptId.toString(),
                        json(values),
                        moveCount,
                        json(progress));
                jdbc.update("""
                        INSERT INTO history_entries(record_id,attempt_id,map_size,completed_millis,elapsed_millis,
                                                    player_tag,scoring_version,value_entries,legacy_accuracy,total_clicks,
                                                    total_miss_clicks,progress_json,puzzle_settings_json,initial_clue_count,share_code)
                        SELECT r.result_id,r.attempt_id,?,DATEDIFF('MILLISECOND',
                            TIMESTAMP WITH TIME ZONE '1970-01-01 00:00:00+00',r.completed_at),
                            ?,?,?,?,?,?,?,?,p.generation_json,?,?
                        FROM results r JOIN attempts a ON a.attempt_id=r.attempt_id
                        JOIN puzzles p ON p.puzzle_id=a.puzzle_id WHERE r.attempt_id=?
                        """, puzzle.definition().columns() + "x" + puzzle.definition().rows(),
                        progress.elapsedMillis,
                        attempt.get("PLAYER_TAG") == null
                                ? jdbc.queryForObject("SELECT settings_json FROM local_settings WHERE singleton_id=1",
                                    (rs, row) -> fromJson(rs.getString(1), LocalSettings.class).playerTag())
                                : attempt.get("PLAYER_TAG"),
                        progress.legacyAccuracy() == null ? "direct-entry-v1" : "legacy-clicks-v1",
                        moveCount, progress.legacyAccuracy(), progress.totalClicks, progress.totalMissClicks,
                        json(progress), PuzzleCode.clueCount(puzzle.definition()),
                        PuzzleCode.encode(puzzle.definition(), puzzle.settings(), store), attemptId.toString());
                jdbc.update("UPDATE results SET player_tag=(SELECT player_tag FROM history_entries WHERE record_id=?) WHERE attempt_id=?",
                        attemptId.toString(), attemptId.toString());
                jdbc.update("UPDATE current_game SET attempt_id=NULL WHERE singleton_id=1 AND attempt_id=?",
                        attemptId.toString());
            }
            AttemptSnapshot response = load(attemptId);
            if (command.type() != AttemptCommand.CommandType.HEARTBEAT) jdbc.update(
                    """
                    INSERT INTO command_receipts
                      (attempt_id, command_id, payload_hash, response_json, revision)
                    VALUES (?, ?, ?, ?, ?)
                    """,
                    attemptId.toString(),
                    command.commandId(),
                    payloadHash,
                    json(response),
                    nextRevision);
            return response;
        });
    }

    public record SavedGame(String id, boolean current, String attemptId, String playerTag, String savedAt,
                            int columns, int rows, String difficulty, boolean assisted,
                            int initialClueCount, String shareCode, Integer filledCells, int editableCells) { }

    public record UnfinishedGame(String gameId, String attemptId, String playerTag, long updatedMillis,
                                 Long elapsedMillis, int columns, int rows, String difficulty, String shape,
                                 int initialClueCount, int filledCells, int editableCells, String shareCode) { }

    public List<UnfinishedGame> unfinishedGames() {
        List<UnfinishedGame> games = jdbc.query(RANKED_UNFINISHED + """
                SELECT a.*,p.columns_count,p.rows_count,p.region_ids,p.givens,p.generation_json
                FROM ranked a JOIN puzzles p ON p.puzzle_id=a.puzzle_id
                WHERE a.latest=1 AND a.game_moves>0
                ORDER BY a.updated_at DESC,a.game_identity
                """, (rs, row) -> {
            String gameId = rs.getString("game_identity");
            try {
                var metadata = rs.getString("generation_json") == null ? null
                        : fromJson(rs.getString("generation_json"), HistoryEntry.PuzzleSettings.class);
                var puzzle = new PuzzleDefinition(TileShape.parse(metadata == null ? null : metadata.shape()),
                        rs.getInt("columns_count"), rs.getInt("rows_count"),
                        intArray(rs.getString("region_ids")), intArray(rs.getString("givens")));
                int[] values = intArray(rs.getString("values_snapshot"));
                int filled = filledCells(puzzle.givens(), values);
                int clues = PuzzleCode.clueCount(puzzle);
                var progress = rs.getString("progress_json") == null ? null
                        : fromJson(rs.getString("progress_json"), GameProgress.class);
                return new UnfinishedGame(gameId, rs.getString("attempt_id"),
                        rs.getString("player_tag"), rs.getTimestamp("updated_at").toInstant().toEpochMilli(),
                        progress == null ? null : progress.elapsedMillis, puzzle.columns(), puzzle.rows(),
                        metadata == null ? null : metadata.difficulty(), puzzle.shape().name(),
                        clues, filled, puzzle.cellCount() - clues, PuzzleCode.encode(puzzle, metadata, store));
            } catch (org.springframework.dao.DataIntegrityViolationException | IllegalStateException exception) {
                LOGGER.warn("Skipping unfinished game {} because its saved board data is unreadable; data was preserved: {}",
                        gameId, exception.getMessage());
                return null;
            }
        }).stream().filter(java.util.Objects::nonNull)
                .filter(game -> hasMinimumProgress(game.filledCells(), game.editableCells())).toList();
        if (games.size() > 10_000)
            throw ApiException.conflict("Unfinished games exceed the 10000-record management limit; preserve a physical backup.");
        return games;
    }

    private static int filledCells(int[] givens, int[] values) {
        if (values.length != givens.length)
            throw new IllegalStateException("Saved values do not match the puzzle dimensions");
        int filled = 0;
        for (int cell = 0; cell < values.length; cell++)
            if (givens[cell] == 0 && values[cell] != 0) filled++;
        return filled;
    }

    private static boolean hasMinimumProgress(int filled, int editable) {
        return editable > 0 && filled * 5 >= editable;
    }

    private boolean hasMinimumProgress(String givensJson, String valuesJson) {
        int[] givens = intArray(givensJson);
        int editable = (int) java.util.Arrays.stream(givens).filter(value -> value == 0).count();
        return hasMinimumProgress(filledCells(givens, intArray(valuesJson)), editable);
    }

    public synchronized int cleanupUnfinishedGames() {
        int deleted = transactions.execute(status -> {
            jdbc.queryForMap("SELECT singleton_id FROM current_game WHERE singleton_id=1 FOR UPDATE");
            var candidates = jdbc.query(RANKED_UNFINISHED + """
                    SELECT a.game_identity,a.values_snapshot,p.givens
                    FROM ranked a JOIN puzzles p ON p.puzzle_id=a.puzzle_id
                    WHERE a.latest=1
                    AND NOT EXISTS (
                        SELECT 1 FROM current_game c JOIN attempts active ON active.attempt_id=c.attempt_id
                        WHERE COALESCE(active.game_id,active.attempt_id)=a.game_identity
                    )
                    AND NOT EXISTS (SELECT 1 FROM saved_games s WHERE s.game_id=a.game_identity)
                    """, (rs, row) -> new CleanupCandidate(rs.getString("game_identity"),
                    rs.getString("givens"), rs.getString("values_snapshot")));
            int removed = 0;
            for (var candidate : candidates) {
                try {
                    if (!hasMinimumProgress(candidate.givensJson(), candidate.valuesJson())
                            && !deleteUnfinishedRecords(candidate.gameId(), true).isEmpty()) removed++;
                } catch (org.springframework.dao.DataIntegrityViolationException | IllegalStateException exception) {
                    LOGGER.warn("Skipping startup cleanup for unfinished game {} because its saved board data is unreadable; data was preserved: {}",
                            candidate.gameId(), exception.getMessage());
                }
            }
            return removed;
        });
        if (deleted > 0) LOGGER.info("Startup cleanup permanently deleted {} unfinished games below 20 percent", deleted);
        return deleted;
    }

    private record CleanupCandidate(String gameId, String givensJson, String valuesJson) { }

    public synchronized List<String> deleteUnfinishedGame(UUID gameId) {
        List<String> deleted = transactions.execute(status -> {
            jdbc.queryForMap("SELECT singleton_id FROM current_game WHERE singleton_id=1 FOR UPDATE");
            return deleteUnfinishedRecords(gameId.toString(), false);
        });
        LOGGER.info("Unfinished game permanently deleted game={} attempts={}", gameId, deleted.size());
        return deleted;
    }

    private List<String> deleteUnfinishedRecords(String gameId, boolean automatic) {
        var rows = jdbc.queryForList("""
                SELECT attempt_id,puzzle_id,status FROM attempts
                WHERE COALESCE(game_id,attempt_id)=? ORDER BY attempt_id FOR UPDATE
                """, gameId);
        if (rows.isEmpty()) {
            if (automatic) return List.of();
            throw ApiException.notFound("Unfinished game not found or already completed");
        }
        boolean recorded = rows.stream().anyMatch(row -> "COMPLETED".equals(row.get("STATUS")))
                || jdbc.queryForObject("""
                    SELECT COUNT(*) FROM attempts a
                    WHERE COALESCE(a.game_id,a.attempt_id)=? AND (
                        EXISTS (SELECT 1 FROM results r WHERE r.attempt_id=a.attempt_id)
                        OR EXISTS (SELECT 1 FROM history_entries h WHERE h.attempt_id=a.attempt_id)
                    )
                    """, Integer.class, gameId) > 0;
        if (recorded) {
            if (automatic) return List.of();
            throw ApiException.conflict("Completed games cannot be permanently deleted from the unfinished leaderboard");
        }
        if (automatic) {
            boolean protectedGame = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM current_game c JOIN attempts a ON a.attempt_id=c.attempt_id
                    WHERE COALESCE(a.game_id,a.attempt_id)=?
                    """, Integer.class, gameId) > 0
                    || !jdbc.queryForList("SELECT game_id FROM saved_games WHERE game_id=?", gameId).isEmpty();
            if (protectedGame) return List.of();
            var latest = jdbc.queryForMap(RANKED_UNFINISHED + """
                    SELECT a.values_snapshot,p.givens FROM ranked a JOIN puzzles p ON p.puzzle_id=a.puzzle_id
                    WHERE a.latest=1 AND a.game_identity=?
                    """, gameId);
            if (hasMinimumProgress(text(latest.get("GIVENS")), text(latest.get("VALUES_SNAPSHOT"))))
                return List.of();
        }
        List<String> ids = rows.stream().map(row -> (String) row.get("ATTEMPT_ID")).toList();
        jdbc.update("""
                UPDATE current_game SET attempt_id=NULL WHERE singleton_id=1 AND attempt_id IN (
                    SELECT attempt_id FROM attempts WHERE COALESCE(game_id,attempt_id)=?
                )
                """, gameId);
        jdbc.update("DELETE FROM saved_games WHERE game_id=?", gameId);
        jdbc.update("""
                DELETE FROM command_receipts WHERE attempt_id IN (
                    SELECT attempt_id FROM attempts WHERE COALESCE(game_id,attempt_id)=?
                )
                """, gameId);
        jdbc.update("""
                DELETE FROM creation_receipts WHERE attempt_id IN (
                    SELECT attempt_id FROM attempts WHERE COALESCE(game_id,attempt_id)=?
                )
                """, gameId);
        jdbc.update("DELETE FROM assisted_games WHERE game_id=?", gameId);
        jdbc.update("DELETE FROM attempts WHERE COALESCE(game_id,attempt_id)=?", gameId);
        for (String puzzleId : rows.stream().map(row -> (String) row.get("PUZZLE_ID")).distinct().toList())
            jdbc.update("""
                    DELETE FROM puzzles WHERE puzzle_id=?
                    AND NOT EXISTS (SELECT 1 FROM attempts WHERE puzzle_id=?)
                    AND NOT EXISTS (SELECT 1 FROM saved_games WHERE puzzle_id=?)
                    """, puzzleId, puzzleId, puzzleId);
        return ids;
    }

    public AttemptSnapshot saveWheelNotes(UUID id, SavedGameController.WheelNotesRequest request) {
        return transactions.execute(status -> {
            Map<String, Object> row = lockAttempt(id);
            if ("COMPLETED".equals(row.get("STATUS"))) throw ApiException.conflict("Completed games cannot be edited");
            if (!request.editorSessionId().equals(row.get("EDITOR_SESSION_ID"))
                    || timestamp(row.get("EDITOR_LEASE_EXPIRES_AT")) == null
                    || !timestamp(row.get("EDITOR_LEASE_EXPIRES_AT")).isAfter(clock.now()))
                throw ApiException.conflict("The editor lease expired or belongs to another tab");
            PuzzleDefinition puzzle = loadPuzzle((String) row.get("PUZZLE_ID")).definition();
            GameProgress progress = progress(row, puzzle.cellCount());
            if (request.notes().length != puzzle.cellCount()) throw ApiException.badRequest("Invalid scratch notes");
            for (int i = 0; i < request.notes().length; i++) {
                if (request.notes()[i] < 0 || request.notes()[i] > puzzle.regionSizeAt(i)
                        || ((puzzle.givenAt(i) != 0 || progress.hintValues[i] != 0) && request.notes()[i] != 0))
                    throw ApiException.badRequest("Invalid scratch notes");
            }
            jdbc.update("UPDATE attempts SET wheel_notes=?, updated_at=CURRENT_TIMESTAMP WHERE attempt_id=?",
                    json(request.notes()), id.toString());
            return load(id);
        });
    }

    public List<SavedGame> savedGames() {
        return jdbc.query("""
                SELECT 'current' AS save_id, TRUE AS is_current, a.attempt_id, a.player_tag, a.updated_at AS saved_at,
                       p.columns_count, p.rows_count, p.generation_json, p.region_ids, p.givens, a.values_snapshot,
                       EXISTS(SELECT 1 FROM assisted_games g WHERE g.game_id=COALESCE(a.game_id,a.attempt_id)) AS assisted
                FROM current_game c JOIN attempts a ON a.attempt_id=c.attempt_id
                JOIN puzzles p ON p.puzzle_id=a.puzzle_id WHERE a.status <> 'COMPLETED'
                UNION ALL
                SELECT s.game_id, FALSE, NULL, s.player_tag, s.saved_at, p.columns_count, p.rows_count, p.generation_json, p.region_ids, p.givens,
                       s.values_snapshot,
                       EXISTS(SELECT 1 FROM assisted_games g WHERE g.game_id=s.game_id)
                FROM saved_games s JOIN puzzles p ON p.puzzle_id=s.puzzle_id
                ORDER BY saved_at DESC
                """, (rs, row) -> {
            String settings = rs.getString("generation_json");
            var metadata = settings == null ? null : fromJson(settings, HistoryEntry.PuzzleSettings.class);
            var puzzle = new PuzzleDefinition(TileShape.parse(metadata == null ? null : metadata.shape()),
                    rs.getInt("columns_count"), rs.getInt("rows_count"),
                    intArray(rs.getString("region_ids")), intArray(rs.getString("givens")));
            int clues = PuzzleCode.clueCount(puzzle);
            Integer filled;
            try {
                filled = filledCells(puzzle.givens(), intArray(rs.getString("values_snapshot")));
            } catch (org.springframework.dao.DataIntegrityViolationException | IllegalStateException exception) {
                // An unreadable snapshot must not hide the rest of the save list.
                filled = null;
            }
            return new SavedGame(rs.getString("save_id"), rs.getBoolean("is_current"), rs.getString("attempt_id"),
                    rs.getString("player_tag"), rs.getObject("saved_at", java.time.OffsetDateTime.class).toInstant().toString(),
                    rs.getInt("columns_count"), rs.getInt("rows_count"),
                    metadata == null ? null : metadata.difficulty(),
                    rs.getBoolean("assisted"), clues, PuzzleCode.encode(puzzle, metadata, store),
                    filled, puzzle.cellCount() - clues);
        });
    }

    public void saveGame(UUID id, SavedGameController.SaveRequest request) {
        transactions.executeWithoutResult(status -> {
            Map<String, Object> row = lockAttempt(id);
            if ("COMPLETED".equals(row.get("STATUS"))) throw ApiException.conflict("Completed games cannot be saved");
            if (!request.editorSessionId().equals(row.get("EDITOR_SESSION_ID"))
                    || timestamp(row.get("EDITOR_LEASE_EXPIRES_AT")) == null
                    || !timestamp(row.get("EDITOR_LEASE_EXPIRES_AT")).isAfter(clock.now()))
                throw ApiException.conflict("The editor lease expired or belongs to another tab");
            if (request.expectedRevision() != ((Number) row.get("REVISION")).longValue())
                throw ApiException.conflict("The attempt changed; reload before saving");
            String tag = request.playerTag().toUpperCase(java.util.Locale.ROOT);
            String gameId = jdbc.queryForObject("SELECT COALESCE(game_id,attempt_id) FROM attempts WHERE attempt_id=?", String.class, id.toString());
            GameProgress progress = progress(row, intArray(text(row.get("VALUES_SNAPSHOT"))).length);
            progress.timerProcessId = null;
            jdbc.update("""
                    MERGE INTO saved_games(game_id,puzzle_id,values_snapshot,progress_json,move_count,player_tag,wheel_notes,saved_at)
                    KEY(game_id) VALUES(?,?,?,?,?,?,?,CURRENT_TIMESTAMP)
                    """, gameId, row.get("PUZZLE_ID"), text(row.get("VALUES_SNAPSHOT")), json(progress),
                    row.get("MOVE_COUNT"), tag, row.get("WHEEL_NOTES"));
            jdbc.update("UPDATE attempts SET player_tag=? WHERE attempt_id=?", tag, id.toString());
        });
    }

    public synchronized AttemptSnapshot loadGame(String id, SavedGameController.LoadRequest request) {
        if (!id.equals("current")) {
            try { UUID.fromString(id); } catch (IllegalArgumentException ex) { throw ApiException.badRequest("Invalid save ID"); }
        }
        return loadGame(id, request, null);
    }

    public synchronized AttemptSnapshot loadUnfinishedGame(UUID id, SavedGameController.LoadRequest request) {
        return loadGame("unfinished:" + id, request, id);
    }

    private AttemptSnapshot loadGame(String id, SavedGameController.LoadRequest request, UUID unfinishedAttemptId) {
        String payloadHash = hash(id + ":" + json(request));
        return transactions.execute(status -> {
            Map<String, Object> receipt = queryOptional("SELECT payload_hash,attempt_id FROM creation_receipts WHERE request_id=?",
                    request.requestId());
            if (receipt != null) {
                if (!payloadHash.equals(receipt.get("PAYLOAD_HASH")))
                    throw ApiException.conflict("The request ID was already used with a different payload");
                return load(UUID.fromString((String) receipt.get("ATTEMPT_ID")));
            }
            jdbc.queryForMap("SELECT singleton_id FROM current_game WHERE singleton_id=1 FOR UPDATE");
            Map<String, Object> source = unfinishedAttemptId != null
                    ? queryOptional("""
                        SELECT COALESCE(a.game_id,a.attempt_id) AS game_id,a.puzzle_id,a.values_snapshot,
                               a.progress_json,a.move_count,a.player_tag,a.status,a.wheel_notes
                        FROM attempts a JOIN attempts requested
                            ON COALESCE(a.game_id,a.attempt_id)=COALESCE(requested.game_id,requested.attempt_id)
                        LEFT JOIN current_game c ON c.attempt_id=a.attempt_id
                        WHERE requested.attempt_id=? AND a.status <> 'COMPLETED'
                        AND NOT EXISTS (
                            SELECT 1 FROM attempts completed WHERE completed.status='COMPLETED'
                            AND COALESCE(completed.game_id,completed.attempt_id)=COALESCE(a.game_id,a.attempt_id)
                        )
                        ORDER BY CASE WHEN c.attempt_id IS NOT NULL THEN 0 ELSE 1 END,
                                 a.updated_at DESC,a.attempt_id DESC
                        FETCH FIRST 1 ROW ONLY FOR UPDATE
                        """, unfinishedAttemptId.toString())
                    : id.equals("current")
                    ? queryOptional("""
                        SELECT COALESCE(a.game_id,a.attempt_id) AS game_id,a.puzzle_id,a.values_snapshot,a.progress_json,a.move_count,a.player_tag,a.status,a.wheel_notes
                        FROM current_game c JOIN attempts a ON a.attempt_id=c.attempt_id
                        WHERE a.status <> 'COMPLETED' FOR UPDATE
                        """)
                    : queryOptional("SELECT * FROM saved_games WHERE game_id=? FOR UPDATE", id);
            if (source == null) throw ApiException.notFound(unfinishedAttemptId == null
                    ? "Saved game not found" : "Unfinished game not found or already completed");
            int[] values = intArray(text(source.get("VALUES_SNAPSHOT")));
            GameProgress progress = progress(source, values.length);
            progress.timerProcessId = null;
            UUID newId = UUID.randomUUID();
            jdbc.update("""
                    INSERT INTO attempts(attempt_id,puzzle_id,values_snapshot,status,revision,editor_session_id,
                        editor_lease_expires_at,move_count,progress_json,game_id,player_tag,wheel_notes)
                    VALUES(?,?,?,'SUSPENDED',0,?,?,?,?,?,?,?)
                    """, newId.toString(), source.get("PUZZLE_ID"), json(values), request.editorSessionId(),
                    Timestamp.from(clock.now().plusSeconds(EDITOR_LEASE_SECONDS)), source.get("MOVE_COUNT"),
                    json(progress), source.get("GAME_ID"), source.get("PLAYER_TAG"), source.get("WHEEL_NOTES"));
            jdbc.update("UPDATE current_game SET attempt_id=? WHERE singleton_id=1", newId.toString());
            jdbc.update("INSERT INTO creation_receipts(request_id,payload_hash,attempt_id) VALUES(?,?,?)",
                    request.requestId(), payloadHash, newId.toString());
            return load(newId);
        });
    }

    public void deleteGame(String id) {
        if (id.equals("current")) {
            if (jdbc.update("UPDATE current_game SET attempt_id=NULL WHERE singleton_id=1 AND attempt_id IS NOT NULL") != 1)
                throw ApiException.notFound("Current game not found");
        } else {
            try { UUID.fromString(id); } catch (IllegalArgumentException ex) { throw ApiException.badRequest("Invalid save ID"); }
            if (jdbc.update("DELETE FROM saved_games WHERE game_id=?", id) != 1)
                throw ApiException.notFound("Saved game not found");
        }
    }

    public ResultSnapshot result(UUID attemptId) {
        Map<String, Object> row = queryOptional(
                "SELECT r.*, a.game_id FROM results r JOIN attempts a ON a.attempt_id=r.attempt_id WHERE r.attempt_id = ?",
                attemptId.toString());
        if (row == null) {
            throw ApiException.notFound("No completed result exists for this attempt");
        }
        return new ResultSnapshot(
                (String) row.get("RESULT_ID"),
                (String) row.get("ATTEMPT_ID"),
                intArray((String) row.get("VALUES_SNAPSHOT")),
                ((Number) row.get("MOVE_COUNT")).intValue(),
                timestamp(row.get("COMPLETED_AT")).toString(),
                (String) row.get("PLAYER_TAG"),
                row.get("PROGRESS_JSON") == null ? null
                        : snapshot(progress(row, intArray(text(row.get("VALUES_SNAPSHOT"))).length), true));
    }

    public AttemptSnapshot receipt(UUID attemptId, String commandId, String editorSessionId) {
        Map<String, Object> receipt = queryOptional(
                """
                SELECT payload_hash, response_json
                FROM command_receipts
                WHERE attempt_id = ? AND command_id = ?
                """,
                attemptId.toString(),
                commandId);
        if (receipt == null) {
            throw ApiException.notFound("No committed receipt exists for this command");
        }
        AttemptSnapshot current = load(attemptId);
        if (!current.editorSessionId().equals(editorSessionId)) {
            throw ApiException.conflict("This tab does not own the active editor lease");
        }
        return current;
    }

    private synchronized void refreshLease(UUID attemptId, String editorSessionId) {
        int updated = jdbc.update(
                """
                UPDATE attempts
                SET editor_lease_expires_at = ?
                WHERE attempt_id = ? AND editor_session_id = ?
                """,
                Timestamp.from(clock.now().plusSeconds(EDITOR_LEASE_SECONDS)),
                attemptId.toString(),
                editorSessionId);
        if (updated != 1) {
            throw ApiException.conflict("This tab no longer owns the active editor lease");
        }
    }

    private void requireMutable(String status) {
        if ("SUSPENDED".equals(status) || "COMPLETED".equals(status)) {
            throw ApiException.conflict("This attempt is not accepting board edits");
        }
    }

    private Map<String, Object> lockAttempt(UUID attemptId) {
        try {
            return jdbc.queryForMap(
                    """
                    SELECT attempt_id, puzzle_id, values_snapshot, status, revision, editor_session_id,
                           editor_lease_expires_at, move_count, progress_json, player_tag, wheel_notes, game_id
                    FROM attempts WHERE attempt_id = ? FOR UPDATE
                    """,
                    attemptId.toString());
        } catch (org.springframework.dao.EmptyResultDataAccessException exception) {
            throw ApiException.notFound("Attempt was not found");
        }
    }

    private AttemptSnapshot load(UUID attemptId) {
        Map<String, Object> attempt = queryOptional(
                """
                SELECT attempt_id, puzzle_id, values_snapshot, status, revision, editor_session_id,
                       editor_lease_expires_at, move_count, progress_json, player_tag, wheel_notes, game_id
                FROM attempts WHERE attempt_id = ?
                """,
                attemptId.toString());
        if (attempt == null) {
            throw ApiException.notFound("Attempt was not found");
        }
        PuzzleRow puzzle = loadPuzzle((String) attempt.get("PUZZLE_ID"));
        return new AttemptSnapshot(
                (String) attempt.get("ATTEMPT_ID"),
                (String) attempt.get("PUZZLE_ID"),
                puzzle.definition().columns(),
                puzzle.definition().rows(),
                puzzle.definition().regionIds(),
                puzzle.definition().givens(),
                intArray((String) attempt.get("VALUES_SNAPSHOT")),
                (String) attempt.get("STATUS"),
                ((Number) attempt.get("REVISION")).longValue(),
                (String) attempt.get("EDITOR_SESSION_ID"),
                timestamp(attempt.get("EDITOR_LEASE_EXPIRES_AT")) == null ? null
                        : timestamp(attempt.get("EDITOR_LEASE_EXPIRES_AT")).toString(),
                ((Number) attempt.get("MOVE_COUNT")).intValue(),
                snapshot(progress(attempt, puzzle.definition().cellCount()), "COMPLETED".equals(attempt.get("STATUS"))),
                puzzle.settings(),
                cellPolygons(puzzle.definition()),
                (String) attempt.get("PLAYER_TAG"),
                attempt.get("WHEEL_NOTES") == null ? null : intArray(text(attempt.get("WHEEL_NOTES"))),
                PuzzleCode.encode(puzzle.definition(), puzzle.settings(), store));
    }

    private static double[][] cellPolygons(PuzzleDefinition definition) {
        if (definition.shape().isSquare()) {
            return null;
        }
        double[][] polygons = new double[definition.cellCount()][];
        for (int cell = 0; cell < polygons.length; cell++) {
            polygons[cell] = definition.topology().polygon(cell);
        }
        return polygons;
    }

    private PuzzleRow loadPuzzle(String puzzleId) {
        Map<String, Object> row = queryOptional(
                """
                SELECT columns_count, rows_count, region_ids, givens, solution, generation_json
                FROM puzzles WHERE puzzle_id = ?
                """,
                puzzleId);
        if (row == null) throw ApiException.notFound("Puzzle was not found");
        Object settings = row.get("GENERATION_JSON");
        HistoryEntry.PuzzleSettings puzzleSettings =
                settings == null ? null : fromJson(text(settings), HistoryEntry.PuzzleSettings.class);
        PuzzleDefinition definition = new PuzzleDefinition(
                TileShape.parse(puzzleSettings == null ? null : puzzleSettings.shape()),
                ((Number) row.get("COLUMNS_COUNT")).intValue(),
                ((Number) row.get("ROWS_COUNT")).intValue(),
                intArray(text(row.get("REGION_IDS"))),
                intArray(text(row.get("GIVENS"))));
        return new PuzzleRow(definition, intArray(text(row.get("SOLUTION"))), puzzleSettings);
    }

    private GameProgress progress(Map<String, Object> row, int cells) {
        Object saved = row.get("PROGRESS_JSON");
        GameProgress current;
        if (saved != null) {
            current = fromJson(text(saved), GameProgress.class);
        } else {
            current = GameProgress.initial(cells, false);
            current.valueEntryCount = ((Number) row.get("MOVE_COUNT")).intValue();
            current.started = !"READY".equals(row.get("STATUS"));
        }
        current.ensureCellArrays(cells);
        current.assisted |= !jdbc.queryForList("SELECT game_id FROM assisted_games WHERE game_id=?", gameId(row)).isEmpty();
        return current;
    }

    private String gameId(Map<String, Object> row) {
        return (String) (row.get("GAME_ID") == null ? row.get("ATTEMPT_ID") : row.get("GAME_ID"));
    }

    private AttemptSnapshot.ProgressSnapshot snapshot(GameProgress progress, boolean completed) {
        progress.ensureCellArrays(progress.notes.length);
        return new AttemptSnapshot.ProgressSnapshot(
                progress.notes, progress.elapsedMillis, progress.started, progress.replay,
                progress.valueEntryCount, completed ? progress.wrongEntryCount : null, progress.candidateRequests,
                progress.explanationRequests, progress.totalClicks, progress.totalMissClicks,
                progress.legacyAccuracy(), progress.directValueEntryUsed, progress.reveals,
                progress.continuousConflictsUsed, progress.showConflicts,
                !progress.undo.isEmpty(), !progress.redo.isEmpty(), progress.checkpoint != null,
                progress.conflicts, progress.candidates, UserMessages.localize(progress.helpMessage), progress.timingSequence,
                progress.assisted, java.util.stream.IntStream.range(0, progress.hintValues.length)
                        .filter(cell -> progress.hintValues[cell] != 0).toArray(), progress.obviousCell);
    }

    private void suspendStaleTimer(UUID id, Map<String, Object> row) {
        if (!"PLAYING".equals(row.get("STATUS"))) return;
        GameProgress progress = progress(row, intArray(text(row.get("VALUES_SNAPSHOT"))).length);
        // Background browsers throttle heartbeats. Lease expiry alone must not stop the timer.
        if (!progress.timerBelongsTo(clock)) {
            long revision = ((Number) row.get("REVISION")).longValue() + 1;
            progress.timerProcessId = null;
            jdbc.update("UPDATE attempts SET status='SUSPENDED', revision=?, progress_json=? WHERE attempt_id=?",
                    revision, json(progress), id.toString());
            row.put("STATUS", "SUSPENDED");
            row.put("REVISION", revision);
            row.put("PROGRESS_JSON", json(progress));
        }
    }

    private Map<String, Object> queryOptional(String sql, Object... args) {
        return jdbc.query(sql, resultSet -> {
            if (!resultSet.next()) {
                return null;
            }
            java.sql.ResultSetMetaData metadata = resultSet.getMetaData();
            Map<String, Object> row = new HashMap<>();
            for (int column = 1; column <= metadata.getColumnCount(); column++) {
                Object value = resultSet.getObject(column);
                if (value instanceof java.sql.Clob clob) {
                    value = clob.getSubString(1, Math.toIntExact(clob.length()));
                }
                row.put(metadata.getColumnLabel(column).toUpperCase(java.util.Locale.ROOT), value);
            }
            return row;
        }, args);
    }

    private String text(Object value) {
        return StoreJson.text(value);
    }

    private String hash(Object value) {
        return StoreJson.checksum(json(value));
    }

    private String json(Object value) {
        return store.write(value);
    }

    private <T> T fromJson(String value, Class<T> targetType) {
        return store.read(value, targetType);
    }

    private int[] intArray(String json) {
        return fromJson(json, int[].class);
    }

    private Instant timestamp(Object value) {
        return switch (value) {
            case null -> null;
            case Timestamp timestamp -> timestamp.toInstant();
            case java.time.OffsetDateTime offsetDateTime -> offsetDateTime.toInstant();
            case Instant instant -> instant;
            default -> throw new IllegalStateException("Unsupported persisted editor-lease timestamp type");
        };
    }

    private record PuzzleRow(PuzzleDefinition definition, int[] solution, HistoryEntry.PuzzleSettings settings) {
    }
}
