package com.apogames.tiwanaku.server;

import com.apogames.tiwanaku.engine.PuzzleDefinition;
import com.apogames.tiwanaku.engine.TileShape;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;

/** Versioned, self-contained starting boards; never includes a solution or player data. */
public final class PuzzleCode {
    public static final int MAX_LENGTH = 8192;
    public record Board(int columns, int rows, int[] regionIds, int[] givens,
                        HistoryEntry.PuzzleSettings settings) {
        public PuzzleDefinition definition() {
            return new PuzzleDefinition(TileShape.parse(settings == null ? null : settings.shape()),
                    columns, rows, regionIds, givens);
        }
    }

    private PuzzleCode() { }

    public static int clueCount(PuzzleDefinition puzzle) {
        return (int) Arrays.stream(puzzle.givens()).filter(value -> value != 0).count();
    }

    public static String encode(PuzzleDefinition puzzle, HistoryEntry.PuzzleSettings settings, StoreJson json) {
        String payload = Base64.getUrlEncoder().withoutPadding().encodeToString(
                json.write(new Board(puzzle.columns(), puzzle.rows(), puzzle.regionIds(), puzzle.givens(), settings))
                        .getBytes(StandardCharsets.UTF_8));
        return "TW1." + payload + "." + StoreJson.checksum(payload).substring(0, 16);
    }

    public static Board decode(String code, StoreJson json) {
        if (code == null || code.length() > MAX_LENGTH)
            throw ApiException.badRequest("Invalid puzzle code");
        String[] parts = code.strip().split("\\.", -1);
        if (parts.length != 3 || !parts[0].equals("TW1") || !parts[1].matches("[A-Za-z0-9_-]+")
                || !StoreJson.checksum(parts[1]).substring(0, 16).equals(parts[2]))
            throw ApiException.badRequest("Invalid puzzle code");
        try {
            Board board = json.input(new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8), Board.class);
            if (board == null) throw ApiException.badRequest("Invalid puzzle code");
            HistoryService.validatePuzzleSettings(board.settings());
            PuzzleDefinition definition = board.definition();
            if (board.settings() != null && (board.settings().columns() != board.columns()
                    || board.settings().rows() != board.rows()
                    || Arrays.stream(definition.regionIds()).anyMatch(
                            region -> definition.regionSize(region) > board.settings().maxRegionSize())))
                throw ApiException.badRequest("Invalid puzzle code");
            return board;
        } catch (IllegalArgumentException exception) {
            throw ApiException.badRequest("Invalid puzzle code");
        }
    }
}
