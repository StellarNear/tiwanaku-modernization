package com.apogames.tiwanaku.server;

import com.apogames.tiwanaku.engine.PuzzleDefinition;
import com.apogames.tiwanaku.engine.TileShape;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.util.Base64;
import java.nio.charset.StandardCharsets;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class PuzzleCodeTest {
    private final StoreJson json = new StoreJson(new ObjectMapper());

    @Test void preservesEveryTileRuleAndMetadataWithoutDependingOnTheGenerator() {
        for (TileShape shape : TileShape.values()) {
            var settings = new HistoryEntry.PuzzleSettings(1, 1, 9, "GODLIKE",
                    Long.toString(Long.MIN_VALUE), "old-engine", "old-generator", shape.name());
            var puzzle = new PuzzleDefinition(shape, 1, 1, new int[]{0}, new int[]{1});
            String code = PuzzleCode.encode(puzzle, settings, json);
            var decoded = PuzzleCode.decode(" \n" + code + "\n ", json);
            assertEquals(shape, decoded.definition().shape());
            assertEquals(settings, decoded.settings());
            assertArrayEquals(puzzle.givens(), decoded.givens());
            assertEquals(code, PuzzleCode.encode(decoded.definition(), decoded.settings(), json));
        }
    }

    @Test void largestBoardFitsAndKeepsEmptyCellsAndRegionsExactly() {
        int[] regions = IntStream.range(0, 240).map(cell -> cell / 5).toArray();
        int[] givens = new int[240];
        givens[239] = 5;
        var puzzle = new PuzzleDefinition(20, 12, regions, givens);
        String code = PuzzleCode.encode(puzzle, null, json);
        assertTrue(code.length() <= PuzzleCode.MAX_LENGTH);
        var board = PuzzleCode.decode(code, json);
        assertArrayEquals(regions, board.regionIds());
        assertArrayEquals(givens, board.givens());
        assertEquals(1, PuzzleCode.clueCount(board.definition()));
        assertNull(board.settings());
    }

    @Test void rejectsDamageUnsupportedVersionsAndInvalidBoardsEvenWithAValidChecksum() {
        String code = PuzzleCode.encode(new PuzzleDefinition(2, 1, new int[]{0, 0}, new int[]{1, 0}), null, json);
        assertThrows(ApiException.class, () -> PuzzleCode.decode(code + "a", json));
        assertThrows(ApiException.class, () -> PuzzleCode.decode(code.replace("TW1.", "TW2."), json));
        assertThrows(ApiException.class, () -> PuzzleCode.decode("x".repeat(8193), json));
        String invalid = Base64.getUrlEncoder().withoutPadding().encodeToString(
                json.write(new PuzzleCode.Board(2, 1, new int[]{0}, new int[]{1}, null))
                        .getBytes(StandardCharsets.UTF_8));
        assertThrows(ApiException.class, () -> PuzzleCode.decode(
                "TW1." + invalid + "." + StoreJson.checksum(invalid).substring(0, 16), json));
    }
}
