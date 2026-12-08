package com.apogames.tiwanaku.engine;

import org.junit.jupiter.api.Test;

import java.io.BufferedWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

class AreaFiveStudyTest {
    private record Configuration(TileShape shape, int columns, int rows, int start, int count) { }
    private record Propagation(int filled, int initialForced, int waves, double candidates, double entropy) { }

    @Test
    void measureAreaFive() throws Exception {
        Path output = Path.of(System.getProperty("study.output"));
        Files.createDirectories(output);
        try (BufferedWriter samples = Files.newBufferedWriter(output.resolve("samples.csv"));
             BufferedWriter attempts = Files.newBufferedWriter(output.resolve("attempts.csv"));
             BufferedWriter boards = Files.newBufferedWriter(output.resolve("boards.jsonl"))) {
            samples.write("shape,size,baseSeed,actualSeed,status,tries,millis,nodes,cells,clues,regions,"
                    + "region1Cells,region2Cells,region3Cells,region4Cells,region5Cells,initialForced,"
                    + "propagated,propagationFraction,waves,meanCandidates,entropyPerEmpty,"
                    + "boundedStatus,boundedEliminations,boundedFraction,exactNodes\n");
            attempts.write("shape,size,baseSeed,try,actualSeed,status,termination,partitions,nodes,millis\n");
            List<Configuration> configurations = List.of(
                    new Configuration(TileShape.SQUARE, 15, 10, 10, 40),
                    new Configuration(TileShape.SQUARE, 20, 12, 10, 40),
                    new Configuration(TileShape.PENTAGON_CORNERS, 15, 10, 2, 48),
                    new Configuration(TileShape.PENTAGON_CORNERS, 20, 12, 1, 9));
            for (Configuration configuration : configurations) {
                for (int seed = configuration.start; seed < configuration.start + configuration.count; seed++) {
                    measure(configuration, seed, samples, attempts, boards);
                }
                System.out.printf("AREA5 complete %s %dx%d seeds=%d..%d%n", configuration.shape,
                        configuration.columns, configuration.rows, configuration.start,
                        configuration.start + configuration.count - 1);
            }
        }
    }

    private void measure(Configuration config, long baseSeed, BufferedWriter samples,
                         BufferedWriter attempts, BufferedWriter boards) throws Exception {
        String size = config.columns == 15 ? "Uber" : "Titan";
        long began = System.nanoTime();
        long actualSeed = baseSeed;
        long totalNodes = 0;
        int tries = 0;
        GeneratedPuzzle result;
        do {
            long left = Duration.ofSeconds(120).toNanos() - (System.nanoTime() - began);
            long attemptBegan = System.nanoTime();
            result = new PuzzleGenerator().generate(new GenerationSpec(
                    config.shape, config.columns, config.rows, 5, Difficulty.GODLIKE,
                    actualSeed, 200, 4_000_000,
                    Duration.ofNanos(Math.max(1, Math.min(Duration.ofSeconds(40).toNanos(), left))),
                    new CancellationToken()));
            tries++;
            totalNodes += result.visitedNodes();
            attempts.write(String.format(Locale.ROOT, "%s,%s,%d,%d,%d,%s,%s,%d,%d,%d%n",
                    config.shape, size, baseSeed, tries, actualSeed, result.status(),
                    result.termination(), result.partitionAttempts(), result.visitedNodes(),
                    (System.nanoTime() - attemptBegan) / 1_000_000));
            attempts.flush();
            if (result.status() == GenerationStatus.GENERATED
                    || System.nanoTime() - began > Duration.ofSeconds(118).toNanos()) break;
            actualSeed = baseSeed ^ (tries * 0x9E3779B97F4A7C15L);
        } while (true);

        List<String> row = new ArrayList<>(List.of(config.shape.name(), size, Long.toString(baseSeed),
                Long.toString(actualSeed), result.status().name(), Integer.toString(tries),
                Long.toString((System.nanoTime() - began) / 1_000_000), Long.toString(totalNodes)));
        if (result.status() == GenerationStatus.GENERATED) {
            PuzzleDefinition puzzle = result.puzzle();
            assertTrue(BoardRules.isValidCompleteBoard(puzzle, result.solution()));
            int clues = (int) Arrays.stream(puzzle.givens()).filter(value -> value != 0).count();
            int empty = puzzle.cellCount() - clues;
            Propagation propagation = propagate(puzzle, result.solution());
            LogicalSolver.Result bounded = new LogicalSolver().solve(puzzle, options());
            assertNotEquals(LogicalSolver.Status.CONTRADICTION, bounded.status());
            if (bounded.status() == LogicalSolver.Status.SOLVED)
                assertArrayEquals(result.solution(), bounded.values());
            SearchResult proof = new ExactCoverSolver().solve(puzzle, options());
            assertEquals(UniquenessStatus.PROVEN_UNIQUE, proof.status());
            row.addAll(List.of(Integer.toString(puzzle.cellCount()), Integer.toString(clues),
                    Integer.toString(puzzle.regionCount())));
            for (int regionSize = 1; regionSize <= 5; regionSize++) {
                int count = 0;
                for (int c = 0; c < puzzle.cellCount(); c++)
                    if (puzzle.regionSizeAt(c) == regionSize) count++;
                row.add(Integer.toString(count));
            }
            row.addAll(List.of(Integer.toString(propagation.initialForced), Integer.toString(propagation.filled),
                    Double.toString((double) propagation.filled / empty), Integer.toString(propagation.waves),
                    Double.toString(propagation.candidates), Double.toString(propagation.entropy),
                    bounded.status().name(), Integer.toString(bounded.contradictionEliminations()),
                    Double.toString((double) (Arrays.stream(bounded.values()).filter(v -> v != 0).count() - clues) / empty),
                    Long.toString(proof.visitedNodes())));
            boards.write("{\"shape\":\"" + config.shape + "\",\"max\":5,\"size\":\"" + size
                    + "\",\"baseSeed\":" + baseSeed + ",\"actualSeed\":" + actualSeed
                    + ",\"columns\":" + config.columns + ",\"rows\":" + config.rows
                    + ",\"regions\":" + Arrays.toString(puzzle.regionIds())
                    + ",\"givens\":" + Arrays.toString(puzzle.givens())
                    + ",\"solution\":" + Arrays.toString(result.solution()) + "}\n");
            boards.flush();
        } else {
            while (row.size() < 26) row.add("");
        }
        assertEquals(26, row.size());
        samples.write(String.join(",", row) + "\n");
        samples.flush();
        if (config.shape == TileShape.PENTAGON_CORNERS && size.equals("Titan"))
            System.out.printf("AREA5 pentagon Titan seed=%d status=%s tries=%d timeMs=%s propagation=%s%n",
                    baseSeed, result.status(), tries, row.get(6), row.get(18));
    }

    private Propagation propagate(PuzzleDefinition puzzle, int[] solution) {
        int[] values = puzzle.givens();
        List<List<Integer>> members = new ArrayList<>();
        for (int r = 0; r < puzzle.regionCount(); r++) members.add(new ArrayList<>());
        for (int c = 0; c < values.length; c++) members.get(puzzle.regionIdAt(c)).add(c);
        int filled = 0, waves = 0, initial = 0;
        double meanCandidates = 0, entropy = 0;
        while (true) {
            int[] masks = new int[values.length];
            int[] forced = new int[values.length];
            for (int c = 0; c < values.length; c++) {
                int mask = (1 << puzzle.regionSizeAt(c)) - 1;
                for (int peer : members.get(puzzle.regionIdAt(c)))
                    if (peer != c && values[peer] != 0) mask &= ~(1 << (values[peer] - 1));
                for (int peer : puzzle.topology().conflictNeighbors(c))
                    if (values[peer] != 0) mask &= ~(1 << (values[peer] - 1));
                if (values[c] != 0) mask &= 1 << (values[c] - 1);
                assertNotEquals(0, mask);
                masks[c] = mask;
                if (values[c] == 0 && Integer.bitCount(mask) == 1)
                    forced[c] = Integer.numberOfTrailingZeros(mask) + 1;
                if (waves == 0 && values[c] == 0) {
                    meanCandidates += Integer.bitCount(mask);
                    entropy += Math.log(Integer.bitCount(mask)) / Math.log(2);
                }
            }
            for (List<Integer> region : members) {
                for (int value = 1; value <= region.size(); value++) {
                    int count = 0, position = -1;
                    for (int c : region) if ((masks[c] & (1 << (value - 1))) != 0) {
                        count++;
                        position = c;
                    }
                    assertTrue(count > 0);
                    if (count == 1 && values[position] == 0) {
                        assertTrue(forced[position] == 0 || forced[position] == value);
                        forced[position] = value;
                    }
                }
            }
            int count = 0;
            for (int c = 0; c < values.length; c++) if (forced[c] != 0) {
                assertEquals(solution[c], forced[c]);
                values[c] = forced[c];
                count++;
            }
            if (waves == 0) {
                initial = count;
                int empty = (int) Arrays.stream(puzzle.givens()).filter(v -> v == 0).count();
                meanCandidates /= empty;
                entropy /= empty;
            }
            if (count == 0) return new Propagation(filled, initial, waves, meanCandidates, entropy);
            filled += count;
            waves++;
        }
    }

    private SolverOptions options() {
        return new SolverOptions(8_000_000, Duration.ofSeconds(30), 123, new CancellationToken());
    }
}
