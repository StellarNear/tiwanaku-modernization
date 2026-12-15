import { z } from "zod";
import {
  difficultySchema,
  loadBootstrap,
  request,
  tileShapeSchema,
} from "./api";
import { t } from "./i18n";

const integer = z.number().int().safe().nonnegative();
export const settingsSchema = z.strictObject({
  locale: z.enum(["fr", "en", "de"]),
  theme: z.enum(["dark", "light", "high-contrast"]),
  reducedDetail: z.boolean(),
  showConflicts: z.boolean(),
  preset: z.enum(["3x3", "4x4", "5x5", "7x5", "9x5", "15x10", "20x12"]),
  maxRegionSize: integer.min(5).max(9),
  difficulty: difficultySchema,
  playerTag: z.string().regex(/^[A-Za-z]{0,3}$/),
  shape: tileShapeSchema,
});
export const settingsSnapshotSchema = z.strictObject({
  revision: integer,
  settings: settingsSchema,
});
export type LocalSettings = z.infer<typeof settingsSchema>;
export const historyEntrySchema = z.strictObject({
  initialClueCount: integer.max(240).nullable().optional(),
  shareCode: z.string().min(1).max(8192).nullable().optional(),
  recordId: z.uuid(),
  attemptId: z.uuid().nullable(),
  mapSize: z.string().min(1).max(64),
  completedMillis: integer.nullable(),
  elapsedMillis: integer.nullable(),
  playerTag: z.string().max(128).nullable(),
  scoringVersion: z.enum([
    "direct-entry-v1",
    "legacy-clicks-v1",
    "unrecorded-v0",
  ]),
  valueEntries: integer.nullable(),
  legacyAccuracy: integer.max(100).nullable(),
  totalClicks: integer.nullable(),
  totalMissClicks: integer.nullable(),
  assisted: z.boolean().default(false),
  assistance: z
    .strictObject({
      wrongEntries: integer.nullable(),
      candidates: integer,
      explanations: integer,
      reveals: integer,
      continuousConflicts: z.boolean(),
      replay: z.boolean(),
    })
    .nullable(),
  puzzleSettings: z
    .strictObject({
      columns: integer.min(1).max(240),
      rows: integer.min(1).max(240),
      maxRegionSize: integer.min(5).max(9),
      difficulty: difficultySchema,
      seed: z.string().regex(/^-?[0-9]{1,19}$/),
      engineVersion: z.string().max(64),
      generatorVersion: z.string().max(64),
      shape: tileShapeSchema,
    })
    .nullable(),
});
export type HistoryEntry = z.infer<typeof historyEntrySchema>;
export const unfinishedGameSchema = z
  .strictObject({
    gameId: z.uuid(),
    attemptId: z.uuid(),
    playerTag: z.string().nullable(),
    updatedMillis: integer,
    elapsedMillis: integer.nullable(),
    columns: integer.min(1).max(240),
    rows: integer.min(1).max(240),
    difficulty: difficultySchema.nullable(),
    shape: tileShapeSchema,
    initialClueCount: integer.max(240),
    filledCells: integer.max(240),
    editableCells: integer.max(240),
    shareCode: z.string().min(1).max(8192),
  })
  .refine(
    (game) =>
      game.columns * game.rows <= 240 &&
      game.initialClueCount + game.editableCells === game.columns * game.rows &&
      game.filledCells <= game.editableCells,
    "Invalid unfinished game progress",
  );
export type UnfinishedGame = z.infer<typeof unfinishedGameSchema>;
export const unfinishedGamesSchema = z.array(unfinishedGameSchema).max(10_000);
export const deletedUnfinishedSchema = z.strictObject({
  deletedAttemptIds: z.array(z.uuid()),
  entries: unfinishedGamesSchema,
});
export const historySchema = z.strictObject({
  entries: z.array(historyEntrySchema).max(10_000),
  summary: z.strictObject({
    count: integer,
    knownElapsedCount: integer,
    elapsedSum: integer,
    legacyAccuracyCount: integer,
    legacyAccuracyMedian: z.number().min(0).max(100).nullable(),
  }),
});
export const archiveSchema = z.strictObject({
  schemaVersion: z.literal(1),
  checksum: z.string().regex(/^[a-f0-9]{64}$/),
  payload: z.string(),
});
export const previewSchema = z.strictObject({
  fingerprint: z.string().regex(/^[a-f0-9]{64}$/),
  entries: z.array(historyEntrySchema),
  rejected: z.array(z.string()),
  alreadyImported: z.boolean(),
});
export const outcomeSchema = z.strictObject({
  fingerprint: z.string(),
  imported: integer,
  rejected: z.array(z.string()),
  alreadyImported: z.boolean(),
});
export const sourceSchema = z.strictObject({ source: z.string() });

export const playerTagPattern = /^[A-Za-z]{1,3}$/;
export function playersFrom(entries: HistoryEntry[], extra: string[] = []) {
  return [
    ...new Set(
      [...entries.map((entry) => entry.playerTag?.trim() ?? ""), ...extra]
        .map((tag) => tag.toUpperCase())
        .filter((tag) => playerTagPattern.test(tag)),
    ),
  ].sort((first, second) => first.localeCompare(second));
}
export async function loadPlayers(extra: string[] = []) {
  const all = await dataRequest(
    "/api/v1/history?player=&mapSize=&scoring=&assistance=&sort=date-desc",
    historySchema,
  );
  return playersFrom(all.entries, extra);
}
export function assignPlayer(recordId: string, playerTag: string) {
  return dataRequest(`/api/v1/history/${recordId}/player`, historySchema, {
    method: "POST",
    body: JSON.stringify({ playerTag }),
  });
}

export async function dataRequest<T>(
  path: string,
  schema: z.ZodType<T>,
  init: RequestInit = {},
) {
  return request(await loadBootstrap(), path, schema, init);
}
/** Injected by the Android app, whose WebView cannot save blob: downloads by itself. */
interface AndroidDownloads {
  /** Returns "" once saved to Downloads, otherwise the failure reason. */
  saveDownload(filename: string, type: string, base64: string): string;
}
function blobBase64(blob: Blob) {
  return new Promise<string>((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => resolve(String(reader.result).replace(/^[^,]*,/, ""));
    reader.onerror = () =>
      reject(reader.error ?? new Error(String(reader.error)));
    reader.readAsDataURL(blob);
  });
}
export async function download(
  content: BlobPart,
  filename: string,
  type = "application/json",
) {
  const blob = new Blob([content], { type });
  const android = (window as { TiwanakuAndroid?: AndroidDownloads })
    .TiwanakuAndroid;
  if (android) {
    const failure = android.saveDownload(
      filename,
      type,
      await blobBase64(blob),
    );
    if (failure)
      throw new Error(t("historyView.downloadFailed", { reason: failure }));
    return;
  }
  const url = URL.createObjectURL(blob);
  const anchor = document.createElement("a");
  anchor.href = url;
  anchor.download = filename;
  anchor.click();
  window.setTimeout(() => URL.revokeObjectURL(url), 1_000);
}
