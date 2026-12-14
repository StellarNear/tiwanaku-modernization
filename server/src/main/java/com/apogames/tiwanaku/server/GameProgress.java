package com.apogames.tiwanaku.server;

import com.apogames.tiwanaku.engine.PuzzleDefinition;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.ThreadLocalRandom;

public final class GameProgress {
    public int[] notes;
    public long elapsedMillis;
    public boolean started;
    public boolean replay;
    public boolean assisted;
    public int[] hintValues;
    public int valueEntryCount;
    public int wrongEntryCount;
    public long[] clickCounts;
    public long[] clickMissCounts;
    public long totalClicks;
    public long totalMissClicks;
    public boolean directValueEntryUsed;
    public int candidateRequests;
    public int explanationRequests;
    public int reveals;
    public boolean continuousConflictsUsed;
    public boolean showConflicts;
    public List<Frame> undo = new ArrayList<>();
    public List<Frame> redo = new ArrayList<>();
    public Integer valueEditCell;
    // Consecutive clicks on one cell are a single entry judged on the value where the player stops.
    public Integer cycleEntryCell;
    public boolean cycleEntryCounted;
    public boolean cycleEntryWrong;
    public Frame checkpoint;
    public int[] conflicts = new int[0];
    public int[] candidates = new int[0];
    public String helpMessage = "";
    public Integer obviousCell;
    public String timerProcessId;
    public long timerBaselineNanos;
    public long timerBaselineElapsed;
    public long timingSequence;

    public record Frame(int[] values, int[] notes) {
    }

    public static GameProgress initial(int cells, boolean replay) {
        GameProgress progress = new GameProgress();
        progress.notes = new int[cells];
        progress.hintValues = new int[cells];
        progress.clickCounts = new long[cells];
        progress.clickMissCounts = new long[cells];
        progress.replay = replay;
        return progress;
    }

    public void ensureCellArrays(int cells) {
        if (hintValues == null) hintValues = new int[cells];
        if (hintValues.length != cells)
            throw new IllegalStateException("Saved hints do not match the puzzle dimensions");
        if (clickCounts == null || clickMissCounts == null) directValueEntryUsed = true;
        if (clickCounts == null) clickCounts = new long[cells];
        if (clickMissCounts == null) clickMissCounts = new long[cells];
        if (clickCounts.length != cells || clickMissCounts.length != cells)
            throw new IllegalStateException("Saved click statistics do not match the puzzle dimensions");
    }

    public Integer legacyAccuracy() {
        if (directValueEntryUsed) return null;
        if (totalClicks == 0) return 100;
        return (int) Math.round((totalClicks - totalMissClicks) * 100.0 / totalClicks);
    }

    public void startTimer(GameplayClock clock) {
        started = true;
        timerProcessId = clock.processId();
        timerBaselineNanos = clock.nanos();
        timerBaselineElapsed = elapsedMillis;
        timingSequence = 0;
    }

    public boolean timerBelongsTo(GameplayClock clock) {
        return clock.processId().equals(timerProcessId);
    }

    public void acceptTime(Long sequence, Long proposal, GameplayClock clock) {
        if (sequence == null && proposal == null) return;
        if (sequence == null || proposal == null || sequence < 0 || proposal < 0) {
            throw ApiException.badRequest("Timing sequence and cumulative elapsed milliseconds are required together");
        }
        if (!timerBelongsTo(clock)) {
            throw ApiException.conflict("The timer lease changed; resume the saved game");
        }
        if (sequence <= timingSequence) return;
        if (proposal < elapsedMillis) {
            throw ApiException.conflict("The elapsed proposal decreased; reload the saved timer");
        }
        long observed = Math.max(0, (clock.nanos() - timerBaselineNanos) / 1_000_000);
        if (proposal - timerBaselineElapsed > observed + 1_000) {
            throw ApiException.badRequest("Elapsed proposal exceeds active server-observed time plus 1000 ms tolerance");
        }
        elapsedMillis = proposal;
        timingSequence = sequence;
    }

    public void remember(int[] values) {
        undo.add(new Frame(values.clone(), notes.clone()));
        if (undo.size() > 100) undo.removeFirst();
        redo.clear();
        valueEditCell = null;
    }

    public void restore(Frame frame, int[] values) {
        System.arraycopy(frame.values(), 0, values, 0, values.length);
        notes = frame.notes().clone();
        for (int cell = 0; cell < values.length; cell++) {
            if (hintValues[cell] != 0) {
                values[cell] = hintValues[cell];
                notes[cell] = 0;
            }
        }
    }

    public void edit(PuzzleDefinition puzzle, int[] solution, int[] values, int[] wheelNotes, AttemptCommand command) {
        int cell = command.cellIndex() == null ? -1 : command.cellIndex();
        boolean cycling = command.type() == AttemptCommand.CommandType.CYCLE_VALUE;
        boolean continuingCycle = cycling && cycleEntryCell != null && cycleEntryCell == cell;
        if (!continuingCycle) cycleEntryCell = null;
        helpMessage = "";
        obviousCell = null;
        switch (command.type()) {
            case SET_VALUE, CYCLE_VALUE, REVEAL -> {
                if (command.type() == AttemptCommand.CommandType.CYCLE_VALUE
                        && (command.value() == null || Math.abs(command.value()) != 1)) {
                    throw ApiException.badRequest("Cycle direction must be 1 or -1");
                }
                if (command.type() == AttemptCommand.CommandType.CYCLE_VALUE
                        && cell >= 0 && cell < puzzle.cellCount()
                        && (puzzle.givenAt(cell) != 0 || hintValues[cell] != 0)) {
                    registerWastedClick();
                    break;
                }
                requireEditableCell(puzzle, cell);
                int value;
                if (command.type() == AttemptCommand.CommandType.CYCLE_VALUE) {
                    value = Math.floorMod(values[cell] + command.value(), puzzle.regionSizeAt(cell) + 1);
                } else if (command.type() == AttemptCommand.CommandType.REVEAL) {
                    value = solution[cell];
                    reveals++;
                    assisted = true;
                    directValueEntryUsed = true;
                } else {
                    value = command.value() == null ? -1 : command.value();
                }
                if (value < 0 || value > puzzle.regionSizeAt(cell)) {
                    throw ApiException.badRequest("The value exceeds this region's size");
                }
                if (value != values[cell]) {
                    if (command.type() == AttemptCommand.CommandType.REVEAL) {
                        remember(values);
                    } else {
                        if (valueEditCell == null || valueEditCell != cell) remember(values);
                        valueEditCell = cell;
                    }
                    values[cell] = value;
                    notes[cell] = 0;
                    if (command.type() == AttemptCommand.CommandType.CYCLE_VALUE) {
                        registerValueClick(cell, puzzle.regionSizeAt(cell), value);
                    } else {
                        directValueEntryUsed = true;
                    }
                    if (continuingCycle && cycleEntryCounted) {
                        valueEntryCount--;
                        if (cycleEntryWrong) wrongEntryCount--;
                    }
                    boolean wrong = value != 0 && value != solution[cell];
                    if (value != 0) {
                        valueEntryCount++;
                        if (wrong) wrongEntryCount++;
                    }
                    if (cycling) {
                        cycleEntryCell = cell;
                        cycleEntryCounted = value != 0;
                        cycleEntryWrong = wrong;
                    }
                }
            }
            case TOGGLE_NOTE -> {
                requireEditableCell(puzzle, cell);
                if (values[cell] != 0) throw ApiException.conflict("Clear the cell before editing manual notes");
                if (command.value() == null || command.value() < 1
                        || command.value() > puzzle.regionSizeAt(cell)) {
                    throw ApiException.badRequest("The note exceeds this region's size");
                }
                remember(values);
                notes[cell] ^= 1 << (command.value() - 1);
            }
            case UNDO -> {
                if (undo.isEmpty()) throw ApiException.conflict("There is no move to undo");
                assisted = true;
                directValueEntryUsed = true;
                valueEditCell = null;
                redo.add(new Frame(values.clone(), notes.clone()));
                restore(undo.removeLast(), values);
            }
            case REDO -> {
                if (redo.isEmpty()) throw ApiException.conflict("There is no move to redo");
                assisted = true;
                directValueEntryUsed = true;
                valueEditCell = null;
                undo.add(new Frame(values.clone(), notes.clone()));
                restore(redo.removeLast(), values);
            }
            case CHECKPOINT -> {
                checkpoint = new Frame(values.clone(), notes.clone());
                valueEditCell = null;
            }
            case RESTORE_CHECKPOINT -> {
                if (checkpoint == null) throw ApiException.conflict("No checkpoint has been saved");
                assisted = true;
                directValueEntryUsed = true;
                remember(values);
                restore(checkpoint, values);
            }
            case CHECK, SHOW_CONFLICTS -> {
                if (command.type() == AttemptCommand.CommandType.SHOW_CONFLICTS) {
                    if (command.value() == null || command.value() < 0 || command.value() > 1) {
                        throw ApiException.badRequest("Conflict display must be 0 or 1");
                    }

                    showConflicts = command.value() == 1;
                    continuousConflictsUsed |= showConflicts;
                }
                helpMessage = "Highlighted cells contain duplicate values, not necessarily every wrong answer.";
            }
            case CHECK_SOLUTION -> {
                assisted = true;
                conflicts = wrongCells(values, solution);
                helpMessage = conflicts.length == 0
                        ? "All entered values are correct. Empty cells have not been checked."
                        : "Highlighted entries are incorrect. The correct values are not revealed.";
            }
            case HINT -> {
                List<Integer> emptyCells = new ArrayList<>();
                for (int index = 0; index < values.length; index++) {
                    if (puzzle.givenAt(index) == 0 && hintValues[index] == 0 && values[index] == 0
                            && notes[index] == 0 && (wheelNotes == null || wheelNotes[index] == 0)) {
                        emptyCells.add(index);
                    }
                }
                if (emptyCells.isEmpty()) throw ApiException.conflict("No completely empty cell is available for a hint");
                int empty = emptyCells.get(ThreadLocalRandom.current().nextInt(emptyCells.size()));
                values[empty] = solution[empty];
                hintValues[empty] = solution[empty];
                assisted = true;
                reveals++;
                directValueEntryUsed = true;
                valueEntryCount++;
                valueEditCell = null;
                redo.clear();
                helpMessage = "A solution value was revealed as a fixed blue-ringed clue. This game is assisted.";
            }
            case CANDIDATES -> {
                requireEditableCell(puzzle, cell);
                assisted = true;
                candidateRequests++;
                candidates = candidates(puzzle, values, cell);
                helpMessage = "Candidates are legal under visible entries, not a global solvability guarantee.";
            }
            case EXPLAIN -> {
                assisted = true;
                explanationRequests++;
                int[] wrong = wrongCells(values, solution);
                if (wrong.length > 0) {
                    // Deductions from wrong entries could be wrong too, so show the errors like Verify entries.
                    conflicts = wrong;
                    candidates = new int[0];
                    helpMessage = "Highlighted entries are incorrect. Fix them before looking for an obvious cell.";
                    return;
                }
                List<Obvious> found = obviousCells(puzzle, values);
                if (found.isEmpty()) {
                    helpMessage = "No obvious cell right now: every empty cell still has several possible values. "
                            + "Try a random hint.";
                } else {
                    Obvious pick = found.get(ThreadLocalRandom.current().nextInt(found.size()));
                    obviousCell = pick.cell();
                    helpMessage = pick.explanation();
                }
            }
            default -> throw ApiException.badRequest("Not a board command");
        }
        if (command.type() != AttemptCommand.CommandType.CANDIDATES) candidates = new int[0];
        if (command.type() == AttemptCommand.CommandType.CHECK_SOLUTION) return;
        if (showConflicts || command.type() == AttemptCommand.CommandType.CHECK
                || Arrays.stream(values).noneMatch(value -> value == 0)) {
            conflicts = conflicts(puzzle, values);
        } else {
            conflicts = new int[0];
        }
    }

    private void registerValueClick(int cell, int regionSize, int value) {
        totalClicks++;
        clickCounts[cell]++;
        int optimalClicks = value == 0 ? 0 : Math.min(value, regionSize - value + 1);
        long missClicks = Math.max(0, clickCounts[cell] - optimalClicks);
        totalMissClicks += missClicks - clickMissCounts[cell];
        clickMissCounts[cell] = missClicks;
    }

    private void registerWastedClick() {
        totalClicks++;
        totalMissClicks++;
    }

    private void requireEditableCell(PuzzleDefinition puzzle, int cell) {
        if (cell < 0 || cell >= puzzle.cellCount()) throw ApiException.badRequest("A valid cell is required");
        if (puzzle.givenAt(cell) != 0 || hintValues[cell] != 0)
            throw ApiException.conflict("Fixed clues cannot be changed");
    }

    private static boolean related(PuzzleDefinition puzzle, int first, int second) {
        if (puzzle.regionIdAt(first) == puzzle.regionIdAt(second)) return true;
        for (int neighbor : puzzle.topology().conflictNeighbors(first)) {
            if (neighbor == second) return true;
        }
        return false;
    }

    record Obvious(int cell, String explanation) { }

    private static int[] wrongCells(int[] values, int[] solution) {
        List<Integer> wrong = new ArrayList<>();
        for (int index = 0; index < values.length; index++) {
            if (values[index] != 0 && values[index] != solution[index]) wrong.add(index);
        }
        return wrong.stream().mapToInt(Integer::intValue).toArray();
    }

    /** Cells whose value follows directly from visible entries: single candidates and region hidden singles. */
    static List<Obvious> obviousCells(PuzzleDefinition puzzle, int[] values) {
        List<Obvious> found = new ArrayList<>();
        boolean[] seen = new boolean[values.length];
        for (int cell = 0; cell < values.length; cell++) {
            if (values[cell] != 0) continue;
            int[] legal = candidates(puzzle, values, cell);
            if (legal.length != 1) continue;
            TreeSet<Integer> inRegion = new TreeSet<>();
            for (int other = 0; other < values.length; other++) {
                if (other != cell && values[other] != 0 && puzzle.regionIdAt(other) == puzzle.regionIdAt(cell))
                    inRegion.add(values[other]);
            }
            TreeSet<Integer> nearby = new TreeSet<>();
            for (int neighbor : puzzle.topology().conflictNeighbors(cell)) {
                if (values[neighbor] != 0 && !inRegion.contains(values[neighbor])) nearby.add(values[neighbor]);
            }
            StringBuilder text = new StringBuilder("Obvious: the green cell must be " + legal[0]
                    + ". Its region of " + puzzle.regionSizeAt(cell) + " cells");
            if (!inRegion.isEmpty()) text.append(" already contains ").append(join(inRegion));
            if (!inRegion.isEmpty() && !nearby.isEmpty()) text.append(", and");
            if (!nearby.isEmpty()) text.append(" its neighbors contain ").append(join(nearby));
            text.append(", so ").append(legal[0]).append(" is the only value left.");
            found.add(new Obvious(cell, text.toString()));
            seen[cell] = true;
        }
        for (int region = 0; region < puzzle.regionCount(); region++) {
            List<Integer> empty = new ArrayList<>();
            boolean[] present = new boolean[puzzle.regionSize(region) + 1];
            for (int cell = 0; cell < values.length; cell++) {
                if (puzzle.regionIdAt(cell) != region) continue;
                if (values[cell] == 0) empty.add(cell);
                else if (values[cell] <= puzzle.regionSize(region)) present[values[cell]] = true;
            }
            for (int value = 1; value <= puzzle.regionSize(region); value++) {
                if (present[value]) continue;
                int only = -1;
                int places = 0;
                final int needed = value;
                for (int cell : empty) {
                    if (Arrays.stream(candidates(puzzle, values, cell)).anyMatch(legal -> legal == needed)) {
                        places++;
                        only = cell;
                    }
                }
                if (places == 1 && !seen[only]) {
                    seen[only] = true;
                    found.add(new Obvious(only, "Obvious: the green cell must be " + value + ". Its region of "
                            + puzzle.regionSize(region) + " cells still needs a " + value
                            + ", and every other empty cell of that region touches a " + value + "."));
                }
            }
        }
        return found;
    }

    private static String join(TreeSet<Integer> values) {
        return values.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(", "));
    }

    public static int[] candidates(PuzzleDefinition puzzle, int[] values, int cell) {
        List<Integer> legal = new ArrayList<>();
        for (int value = 1; value <= puzzle.regionSizeAt(cell); value++) {
            boolean present = false;
            for (int other = 0; other < values.length; other++) {
                if (other != cell && values[other] == value && related(puzzle, cell, other)) {
                    present = true;
                    break;
                }
            }
            if (!present) legal.add(value);
        }
        return legal.stream().mapToInt(Integer::intValue).toArray();
    }

    public static int[] conflicts(PuzzleDefinition puzzle, int[] values) {
        boolean[] conflict = new boolean[values.length];
        for (int first = 0; first < values.length; first++) {
            if (values[first] == 0) continue;
            for (int second = first + 1; second < values.length; second++) {
                if (values[first] == values[second] && related(puzzle, first, second)) {
                    conflict[first] = true;
                    conflict[second] = true;
                }
            }
        }
        List<Integer> cells = new ArrayList<>();
        for (int cell = 0; cell < values.length; cell++) if (conflict[cell]) cells.add(cell);
        return cells.stream().mapToInt(Integer::intValue).toArray();
    }
}
