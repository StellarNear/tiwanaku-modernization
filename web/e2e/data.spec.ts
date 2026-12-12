import { expect, test } from "@playwright/test";
import { readFile } from "node:fs/promises";
import { createHash } from "node:crypto";
import { z } from "zod";
import {
  archiveSchema,
  historySchema,
  previewSchema,
  settingsSnapshotSchema,
} from "../src/dataApi";
import { bootstrapSchema } from "../src/api";

test.afterEach(async ({ request }) => {
  const bootstrap = bootstrapSchema.parse(
    await (await request.get("/api/v1/bootstrap")).json(),
  );
  const saved = settingsSnapshotSchema.parse(
    await (await request.get("/api/v1/settings")).json(),
  );
  expect(
    (
      await request.post("/api/v1/settings", {
        headers: {
          Origin: "http://localhost:18093",
          "X-Tiwanaku-Token": bootstrap.requestToken,
        },
        data: {
          revision: saved.revision,
          settings: {
            locale: "en",
            theme: "light",
            reducedDetail: false,
            showConflicts: false,
            preset: "7x5",
            maxRegionSize: 5,
            difficulty: "EASY",
            playerTag: "",
          },
        },
      })
    ).ok(),
  ).toBe(true);
});

test("settings and selected player persist after profile clearing without relabeling saved puzzles", async ({
  page,
  browser,
}) => {
  await page.goto("/settings");
  await page
    .getByRole("combobox", { name: "Language", exact: true })
    .selectOption("de");
  await page
    .getByRole("combobox", { name: "Theme", exact: true })
    .selectOption("light");
  await page
    .getByRole("combobox", { name: "Default board", exact: true })
    .selectOption("3x3");
  await page
    .getByRole("combobox", { name: "Default maximum region", exact: true })
    .selectOption("9");
  await page.getByLabel("Current player", { exact: false }).fill("ab");
  await page
    .getByRole("button", { name: "Save settings", exact: true })
    .click();
  await expect(
    page.getByRole("heading", { name: "Einstellungen", exact: true }),
  ).toBeVisible();
  await page.reload();
  await expect(
    page.getByRole("combobox", { name: "Sprache", exact: true }),
  ).toHaveValue("de");
  await expect(page.getByLabel("Current player", { exact: false })).toHaveValue(
    "AB",
  );
  const fresh = await browser.newContext({ baseURL: "http://localhost:18093" });
  try {
    const newPage = await fresh.newPage();
    await newPage.goto("/settings");
    await expect(
      newPage.getByRole("combobox", { name: "Sprache", exact: true }),
    ).toHaveValue("de");
    await expect(
      newPage.getByRole("combobox", { name: "Default board", exact: true }),
    ).toHaveValue("3x3");
    await newPage
      .getByRole("link", { name: "Neues Rätsel", exact: true })
      .click();
    await expect(
      newPage.getByRole("combobox", { name: "BOARD", exact: true }),
    ).toHaveValue("3x3");
  } finally {
    await fresh.close();
  }
});

test("legacy preview/import/filter/edit/export/delete retains raw data and reports corrupt records", async ({
  page,
  request,
}) => {
  await page.goto("/history");
  const raw =
    "P05-LEGACY|1000|80;P05-LEGACY|2000|60|1793110000000|<old>;broken";
  await page.getByLabel("Import source", { exact: true }).fill(raw);
  await page
    .getByRole("button", { name: "Preview import", exact: true })
    .click();
  await expect(page.locator(".import-preview")).toContainText(
    "2 valid records; 1 rejected",
  );
  page.once("dialog", (dialog) => dialog.accept());
  await page
    .getByRole("button", { name: "Confirm import", exact: true })
    .click();
  await expect(
    page.getByText("2 records imported.", { exact: false }),
  ).toBeVisible();
  const playerFilter = page.locator(".history-filters select").first();
  await playerFilter.selectOption("<old>");
  await expect(page.locator(".history-summary")).toContainText("1 results");
  await playerFilter.selectOption("");
  await page
    .getByLabel("Board filter", { exact: true })
    .selectOption("P05-LEGACY");
  await expect(page.locator(".history-summary")).toContainText("2 results");
  await expect(page.locator(".history-summary")).toContainText("3 s");
  await expect(page.locator(".history-summary")).toContainText("70.0%");
  await expect(
    page.locator(".history-table .saved-player").filter({ hasText: "<old>" }),
  ).toBeVisible();
  await expect(page.locator(".history-table thead")).not.toContainText(
    "Method",
  );
  const originalDownload = page.waitForEvent("download");
  await page
    .getByRole("button", {
      name: "Download retained raw import source",
      exact: true,
    })
    .click();
  const original = await originalDownload;
  expect(await readFile((await original.path())!, "utf8")).toBe(raw);
  const exportDownload = page.waitForEvent("download");
  await page
    .getByRole("button", { name: "Export history and settings", exact: true })
    .click();
  const downloaded = await exportDownload;
  const archive = archiveSchema.parse(
    JSON.parse(await readFile((await downloaded.path())!, "utf8")),
  );
  expect(archive.checksum).toHaveLength(64);
  expect(archive.payload).toContain("P05-LEGACY");
  const row = page.locator(".history-table tbody tr").first();
  await row.locator(".saved-player").click();
  await row
    .getByLabel("Player for this result", { exact: true })
    .selectOption("__new__");
  await row.getByLabel("New player tag", { exact: true }).fill("xy");
  await row.getByRole("button", { name: "Add", exact: true }).click();
  await expect(
    page.locator(".saved-player").filter({ hasText: "XY" }),
  ).toHaveCount(1);
  page.once("dialog", (dialog) => dialog.accept());
  await page
    .locator(".history-table tbody tr")
    .first()
    .getByRole("button", { name: "Delete history entry", exact: true })
    .click();
  await expect(page.locator(".history-summary")).toContainText("1 results");
  page.once("dialog", (dialog) => dialog.accept());
  await page
    .getByRole("button", { name: "Confirm import", exact: true })
    .click();
  await expect(
    page.getByText("0 records imported.", { exact: false }),
  ).toBeVisible();
  await expect(page.locator(".history-summary")).toContainText("1 results");
  const backend = historySchema.parse(
    await (await request.get("/api/v1/history?mapSize=P05-LEGACY")).json(),
  );
  expect(backend.entries).toHaveLength(1);
  await page
    .getByRole("combobox", { name: "Import format", exact: true })
    .selectOption("logical");
  await page.getByLabel("Import file", { exact: true }).setInputFiles({
    name: "history.json",
    mimeType: "application/json",
    buffer: Buffer.from(JSON.stringify(archive)),
  });
  await page
    .getByRole("button", { name: "Preview import", exact: true })
    .click();
  await expect(page.locator(".import-preview")).toContainText(
    "2 valid records; 0 rejected",
  );
  page.once("dialog", (dialog) => dialog.accept());
  await page
    .getByRole("button", { name: "Confirm import", exact: true })
    .click();
  await expect(
    page.getByText("0 records imported.", { exact: false }),
  ).toBeVisible();
  await expect(page.locator(".history-summary")).toContainText("1 results");
  await page.reload();
  await page
    .getByLabel("Board filter", { exact: true })
    .selectOption("P05-LEGACY");
  await expect(page.locator(".history-summary")).toContainText("1 results");
});

test("All board combines pure and assisted history and times while preserving filters and Uber labels", async ({
  page,
  request,
}) => {
  const bootstrap = bootstrapSchema.parse(
    await (await request.get("/api/v1/bootstrap")).json(),
  );
  const saved = settingsSnapshotSchema.parse(
    await (await request.get("/api/v1/settings")).json(),
  );
  const headers = {
    Origin: "http://localhost:18093",
    "X-Tiwanaku-Token": bootstrap.requestToken,
  };
  const entries = [
    { mapSize: "15x10", elapsedMillis: 846_000, assisted: false },
    { mapSize: "15x10", elapsedMillis: 3_000, assisted: true },
    { mapSize: "15x10", elapsedMillis: null, assisted: false },
    { mapSize: "3x3", elapsedMillis: 7_000, assisted: true },
  ].map((entry) => ({
    ...entry,
    recordId: crypto.randomUUID(),
    playerTag: "MIX",
    scoringVersion: "unrecorded-v0",
  }));
  const payload = JSON.stringify({
    settings: saved.settings,
    entries: [
      ...entries,
      { ...entries[0], recordId: crypto.randomUUID(), playerTag: "OTH" },
    ],
  });
  const source = JSON.stringify({
    schemaVersion: 1,
    checksum: createHash("sha256").update(payload).digest("hex"),
    payload,
  });
  const preview = previewSchema.parse(
    await (
      await request.post("/api/v1/data/preview", {
        headers,
        data: { source, format: "logical" },
      })
    ).json(),
  );
  expect(
    (
      await request.post("/api/v1/data/import", {
        headers,
        data: {
          source,
          format: "logical",
          fingerprint: preview.fingerprint,
          confirmed: true,
        },
      })
    ).ok(),
  ).toBe(true);

  await page.goto("/history");
  const fame = page.getByRole("button", { name: "Hall of Fame", exact: true });
  const all = page.getByRole("button", { name: "All board", exact: true });
  await expect(fame).toHaveAttribute("aria-pressed", "true");
  await expect(page.locator(".leaderboard-tabs button")).toHaveText([
    "Hall of Fame",
    "Hall of Shame",
    "All board",
  ]);
  await page.getByLabel("Player filter", { exact: true }).selectOption("MIX");
  await page.getByLabel("Board filter", { exact: true }).selectOption("15x10");
  const summary = page.getByLabel("History summary");
  await expect(summary).toContainText("2 results");
  await expect(summary).toContainText("14 min 6 s");
  await expect(page.locator(".history-table tbody tr")).toHaveCount(2);
  await expect(page.locator(".history-table tbody tr").first()).toContainText(
    "Uber · 15 × 10",
  );
  await page
    .getByRole("button", { name: "Hall of Shame", exact: true })
    .click();
  await expect(summary).toContainText("1 results");
  await expect(summary).toContainText("3 s");
  await all.click();
  await expect(all).toHaveAttribute("aria-pressed", "true");
  await expect(summary).toContainText("3 results");
  await expect(summary).toContainText("14 min 9 s");
  await expect(page.locator(".history-table tbody tr")).toHaveCount(3);
  await expect(page.getByLabel("Player filter", { exact: true })).toHaveValue(
    "MIX",
  );
  await expect(page.getByLabel("Board filter", { exact: true })).toHaveValue(
    "15x10",
  );
  await page.getByLabel("Board filter", { exact: true }).selectOption("");
  await expect(summary).toContainText("4 results");
  await expect(summary).toContainText("14 min 16 s");
  await fame.click();
  await expect(summary).toContainText("2 results");
  await all.click();
  await page.reload();
  await expect(fame).toHaveAttribute("aria-pressed", "true");
  await expect(all).toHaveAttribute("aria-pressed", "false");
});

test("difficulty filtering composes with board/player filters and labels legacy TITAN without merging it", async ({
  page,
  request,
}) => {
  const bootstrap = bootstrapSchema.parse(
    await (await request.get("/api/v1/bootstrap")).json(),
  );
  const saved = settingsSnapshotSchema.parse(
    await (await request.get("/api/v1/settings")).json(),
  );
  const headers = {
    Origin: "http://localhost:18093",
    "X-Tiwanaku-Token": bootstrap.requestToken,
  };
  async function importSource(source: string, format: string) {
    const preview = previewSchema.parse(
      await (
        await request.post("/api/v1/data/preview", {
          headers,
          data: { source, format },
        })
      ).json(),
    );
    expect(
      (
        await request.post("/api/v1/data/import", {
          headers,
          data: {
            source,
            format,
            fingerprint: preview.fingerprint,
            confirmed: true,
          },
        })
      ).ok(),
    ).toBe(true);
  }
  await importSource("TITAN|1000|80|1793110000000|DF", "legacy");
  const payload = JSON.stringify({
    settings: saved.settings,
    entries: ["EASY", "HARD"].map((difficulty) => ({
      recordId: crypto.randomUUID(),
      attemptId: null,
      mapSize: "20x12",
      completedMillis: 1793110000000,
      elapsedMillis: 2000,
      playerTag: "DF",
      scoringVersion: "direct-entry-v1",
      valueEntries: 1,
      legacyAccuracy: null,
      totalClicks: null,
      totalMissClicks: null,
      assistance: {
        wrongEntries: 0,
        candidates: 0,
        explanations: 0,
        reveals: 0,
        continuousConflicts: false,
        replay: false,
      },
      puzzleSettings: {
        columns: 20,
        rows: 12,
        maxRegionSize: 5,
        difficulty,
        seed: "7",
        engineVersion: "exact-cover-v1",
        generatorVersion: "organic-minimal-v2",
        shape: "SQUARE",
      },
    })),
  });
  await importSource(
    JSON.stringify({
      schemaVersion: 1,
      checksum: createHash("sha256").update(payload).digest("hex"),
      payload,
    }),
    "logical",
  );
  await page.goto("/history");
  await page.getByLabel("Player filter", { exact: true }).selectOption("DF");
  await expect(page.locator(".history-summary")).toContainText("3 results");
  await expect(page.locator(".history-table")).toContainText("TITAN (legacy)");
  await page.getByLabel("Board filter", { exact: true }).selectOption("20x12");
  await page
    .getByLabel("Difficulty filter", { exact: true })
    .selectOption("HARD");
  await expect(page.locator(".history-summary")).toContainText("1 results");
  await expect(page.locator(".history-summary")).toContainText("2 s");
  await expect(page.locator(".history-table tbody")).toContainText("Hard");
  await expect(page.locator(".history-table tbody")).not.toContainText("Easy");
  // Narrowing difficulty must not remove the other board options.
  await expect(
    page
      .getByLabel("Board filter", { exact: true })
      .locator('option[value="TITAN"]'),
  ).toHaveText("TITAN (legacy)");
  await page
    .getByLabel("Difficulty filter", { exact: true })
    .selectOption("unknown");
  await expect(page.locator(".history-summary")).toContainText("0 results");
  await page.getByLabel("Board filter", { exact: true }).selectOption("TITAN");
  await expect(page.locator(".history-summary")).toContainText("1 results");
  await expect(page.locator(".history-table tbody")).toContainText(
    "TITAN (legacy)",
  );
  const legacy = historySchema.parse(
    await (
      await request.get("/api/v1/history?player=DF&difficulty=unknown")
    ).json(),
  );
  expect(legacy.entries.map((entry) => entry.mapSize)).toEqual(["TITAN"]);
  expect(
    (await request.get("/api/v1/history?difficulty=IMPOSSIBLE")).status(),
  ).toBe(400);
});

test("real legacy TeaVM preference reader recognizes the exact same-origin key without modifying its source", async ({
  page,
}) => {
  await page.goto("/history");
  const raw = "P05-BROWSER|3000|90|1793110000000|ABC|10|1";
  const key = "pref:app:TiwanakuScoreboard:scoreboard_resultss";
  await page.evaluate(({ key, raw }) => localStorage.setItem(key, raw), {
    key,
    raw,
  });
  const legacy = await readFile("../docs/app.js", "utf8");
  const marker = "B.main=C;";
  expect(legacy).toContain(marker);
  // Execute the unchanged compiled legacy WebPreferences constructor; only expose a test reader.
  const fixture = legacy.replace(
    marker,
    `
    B.legacyPreferenceFixture=function(){
      const prefs=B0g(window.localStorage,Bh("app:TiwanakuScoreboard"),0);
      const strings=[], seen=new Set();
      function visit(value,depth){
        if(!value || typeof value!=="object" || depth<0 || seen.has(value)) return;
        seen.add(value);
        if(typeof value.PD==="string") strings.push(value.PD);
        for(const child of Object.values(value)) visit(child,depth-1);
      }
      visit(prefs.a4S,6);
      return {prefix:Bg(prefs.a48),strings};
    };${marker}`,
  );
  await page.route("**/__test__/legacy-reader.js", (route) =>
    route.fulfill({
      contentType: "application/javascript",
      body: fixture,
    }),
  );
  await page.addScriptTag({ url: "/__test__/legacy-reader.js" });
  const decoded = z
    .object({ prefix: z.string(), strings: z.array(z.string()) })
    .parse(await page.evaluate("legacyPreferenceFixture()"));
  expect(decoded.prefix).toBe("pref:app:TiwanakuScoreboard:");
  expect(decoded.strings).toContain(raw);
  expect(decoded.strings).toContain("scoreboard_results");
  page.once("dialog", (dialog) => dialog.accept());
  await page
    .getByRole("button", { name: "Read this origin's legacy key", exact: true })
    .click();
  await expect(page.getByLabel("Import source", { exact: true })).toHaveValue(
    raw,
  );
  await page
    .getByRole("button", { name: "Preview import", exact: true })
    .click();
  await expect(page.locator(".import-preview")).toContainText(
    "1 valid records; 0 rejected",
  );
  page.once("dialog", (dialog) => dialog.accept());
  await page
    .getByRole("button", { name: "Confirm import", exact: true })
    .click();
  await expect(
    page.getByText("1 records imported.", { exact: false }),
  ).toBeVisible();
  expect(await page.evaluate((key) => localStorage.getItem(key), key)).toBe(
    raw,
  );
});

test("history storage errors remain explicit instead of looking like empty success", async ({
  page,
}) => {
  await page.route("**/api/v1/history?*", (route) =>
    route.fulfill({
      status: 503,
      contentType: "application/problem+json",
      body: JSON.stringify({
        detail: "Local storage failed. Check free disk space.",
      }),
    }),
  );
  await page.goto("/history");
  await expect(page.getByRole("alert")).toContainText("Local storage failed");
  await expect(
    page.getByText("No history matches these filters.", { exact: true }),
  ).toHaveCount(0);
});
