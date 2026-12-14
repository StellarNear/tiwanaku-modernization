import { describe, expect, it } from "vitest";
import {
  archiveSchema,
  historyEntrySchema,
  settingsSchema,
  unfinishedGamesSchema,
} from "./dataApi";
import { difficulties } from "./api";

describe("durable data contracts", () => {
  it("validates unfinished progress without accepting accuracy or solution fields", () => {
    const game = {
      gameId: crypto.randomUUID(),
      attemptId: crypto.randomUUID(),
      playerTag: "ABC",
      updatedMillis: 1000,
      elapsedMillis: 5000,
      columns: 3,
      rows: 1,
      difficulty: null,
      shape: "SQUARE",
      initialClueCount: 1,
      filledCells: 1,
      editableCells: 2,
      shareCode: "TW1.payload.checksum",
    };
    expect(unfinishedGamesSchema.parse([game])).toEqual([game]);
    for (const patch of [
      { filledCells: 3 },
      { editableCells: 1 },
      { legacyAccuracy: 90 },
      { wrongEntryCount: 1 },
      { solution: [1, 2, 3] },
    ]) {
      expect(
        unfinishedGamesSchema.safeParse([{ ...game, ...patch }]).success,
      ).toBe(false);
    }
  });
  it("preserves unknown legacy fields rather than synthesizing entry accuracy or settings", () => {
    const legacy = {
      recordId: crypto.randomUUID(),
      attemptId: null,
      mapSize: "SMALL",
      completedMillis: null,
      elapsedMillis: 1000,
      playerTag: "<old>",
      scoringVersion: "legacy-clicks-v1",
      valueEntries: null,
      legacyAccuracy: 75,
      totalClicks: null,
      totalMissClicks: null,
      assistance: null,
      puzzleSettings: null,
    };
    expect(historyEntrySchema.parse(legacy)).toEqual({
      ...legacy,
      assisted: false,
    });
    expect(
      historyEntrySchema.parse({ ...legacy, assisted: true }).assisted,
    ).toBe(true);
    expect(
      historyEntrySchema.safeParse({ ...legacy, elapsedMillis: -1 }).success,
    ).toBe(false);
    expect(
      historyEntrySchema.safeParse({ ...legacy, scoringVersion: "invented" })
        .success,
    ).toBe(false);
    expect(
      historyEntrySchema.safeParse({ ...legacy, extra: true }).success,
    ).toBe(false);
  });
  it("validates durable settings and version/checksum envelope", () => {
    const settings = {
      locale: "en",
      theme: "light",
      reducedDetail: false,
      showConflicts: false,
      preset: "7x5",
      maxRegionSize: 5,
      difficulty: "EASY",
      playerTag: "",
      shape: "SQUARE",
    };
    expect(settingsSchema.parse(settings)).toEqual(settings);
    for (const difficulty of difficulties) {
      expect(settingsSchema.parse({ ...settings, difficulty }).difficulty).toBe(
        difficulty,
      );
    }
    expect(
      settingsSchema.safeParse({ ...settings, playerTag: "123" }).success,
    ).toBe(false);
    expect(
      settingsSchema.safeParse({ ...settings, preset: "2x1" }).success,
    ).toBe(false);
    expect(
      settingsSchema.safeParse({ ...settings, showConflicts: undefined })
        .success,
    ).toBe(false);
    expect(
      archiveSchema.safeParse({
        schemaVersion: 2,
        checksum: "a".repeat(64),
        payload: "{}",
      }).success,
    ).toBe(false);
  });
});
