package com.apogames.tiwanaku.server;

import com.apogames.tiwanaku.engine.Difficulty;
import com.apogames.tiwanaku.engine.TileShape;
import com.apogames.tiwanaku.engine.UniquenessStatus;
import com.apogames.tiwanaku.engine.ExactCoverSolver;
import com.apogames.tiwanaku.engine.LogicalSolver;
import com.apogames.tiwanaku.engine.SolverOptions;
import com.apogames.tiwanaku.engine.CancellationToken;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class GenerationJobServiceTest {
    @Test
    void titanJobsRespectTheTwoMinuteBudgetWithoutWeakeningTheirGuarantees() throws Exception {
        try (GenerationJobService jobs = new GenerationJobService()) {
            int generated = 0;
            for (Difficulty difficulty : new Difficulty[]{Difficulty.HARD, Difficulty.EXTREME, Difficulty.GODLIKE}) {
                for (int[] sample : new int[][]{{5, 0}, {5, 2026}, {5, 3045}, {6, 0}}) {
                    int max = sample[0];
                    long seed = sample[1];
                    var submitted = jobs.submit(new GenerationRequest(20, 12, max, difficulty, seed, TileShape.SQUARE));
                    var job = submitted;
                    long deadline = System.nanoTime() + Duration.ofSeconds(125).toNanos();
                    while (Set.of("QUEUED", "CANCELLING").contains(job.status()) && System.nanoTime() < deadline) {
                        Thread.sleep(20);
                        job = jobs.get(submitted.jobId());
                    }
                    String label = difficulty + " max=" + max + " seed=" + seed;
                    System.out.printf("Titan job %s status=%s tries=%d timeMs=%d%n",
                            label, job.status(), job.tryNumber(), job.elapsedMillis());
                    assertTrue(job.elapsedMillis() < 121_000, label);
                    assertTrue(Set.of("GENERATED", "UNKNOWN", "EXHAUSTED").contains(job.status()), label);
                    if (difficulty == Difficulty.EXTREME && max == 6 && seed == 0) {
                        assertTrue(job.tryNumber() > 1, "The budget-exhausting seed must be retried");
                    }
                    if (!"GENERATED".equals(job.status())) {
                        assertTrue(Set.of("DEADLINE_EXCEEDED", "NODE_BUDGET_EXCEEDED", "EXHAUSTED")
                                .contains(job.termination()), label);
                        assertThrows(ApiException.class, () -> jobs.result(submitted.jobId()), label);
                        continue;
                    }
                    generated++;
                    var result = jobs.result(job.jobId());
                    var options = new SolverOptions(8_000_000, Duration.ofSeconds(30), seed, new CancellationToken());
                    assertEquals(UniquenessStatus.PROVEN_UNIQUE,
                            new ExactCoverSolver().solve(result.puzzle(), options).status(), label);
                    if (difficulty == Difficulty.EXTREME) {
                        assertEquals(LogicalSolver.Status.SOLVED,
                                new LogicalSolver().solve(result.puzzle(), options).status(), label);
                    }
                    assertEquals(difficulty.name(), jobs.settings(job.jobId()).difficulty());
                    assertEquals(Long.toString(result.seed()), jobs.settings(job.jobId()).seed());
                }
            }
            assertTrue(generated > 0, "The sampled jobs must include successfully certified puzzles");
        }
    }
}
