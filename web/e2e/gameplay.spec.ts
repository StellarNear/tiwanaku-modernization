import {
  expect,
  test,
  type APIRequestContext,
  type Page,
} from "@playwright/test";
import {
  attemptSchema,
  bootstrapSchema,
  jobSchema,
  resultSchema,
  savedGamesSchema,
} from "../src/api";
import { settingsSnapshotSchema } from "../src/dataApi";

async function dismissBusted(page: Page, text: string) {
  const dialog = page.getByRole("dialog", { name: "Busted!" });
  await expect(dialog).toContainText(text);
  await expect(dialog).toContainText("Hall of Shame");
  await dialog.getByRole("button", { name: "I regret nothing" }).click();
  await expect(dialog).not.toBeVisible();
}

async function openGame(
  page: Page,
  request: APIRequestContext,
  columns = 3,
  rows = 3,
  shape = "SQUARE",
) {
  const bootstrap = bootstrapSchema.parse(
    await (await request.get("/api/v1/bootstrap")).json(),
  );
  const headers = {
    Origin: "http://localhost:18093",
    "X-Tiwanaku-Token": bootstrap.requestToken,
  };
  const job = jobSchema.parse(
    await (
      await request.post("/api/v1/generation-jobs", {
        headers,
        data: {
          columns,
          rows,
          maxRegionSize: 5,
          difficulty: "EASY",
          seed: 3045,
          shape,
        },
      })
    ).json(),
  );
  await expect
    .poll(
      async () =>
        jobSchema.parse(
          await (
            await request.get(`/api/v1/generation-jobs/${job.jobId}`)
          ).json(),
        ).status,
    )
    .toBe("GENERATED");
  const editorSessionId = crypto.randomUUID();
  const board = attemptSchema.parse(
    await (
      await request.post("/api/v1/attempts", {
        headers,
        data: {
          requestId: crypto.randomUUID(),
          generationJobId: job.jobId,
          editorSessionId,
        },
      })
    ).json(),
  );
  await page.goto("/setup");
  await page.evaluate(
    ({ id, editor }) => {
      sessionStorage.setItem("tiwanaku.attemptId", id);
      sessionStorage.setItem("tiwanaku.editorSessionId", editor);
    },
    { id: board.attemptId, editor: editorSessionId },
  );
  await page.goto("/play");
  await expect(
    page.locator(shape === "SQUARE" ? ".cell" : ".poly-cell"),
  ).toHaveCount(columns * rows);
  await expect(page.locator(".board-meta")).toContainText("READY");
  return { board, headers, editorSessionId };
}

test("unfinished cross permanently deletes the current game and manual save only after confirmation", async ({
  page,
  request,
}) => {
  const { board, editorSessionId } = await openGame(page, request, 2, 1);
  const cell = board.givens.indexOf(0);
  await page.locator(".cell").nth(cell).focus();
  await page.keyboard.press(String(board.givens[1 - cell]));
  await expect(page.locator(".board-meta")).toContainText("PLAYING");
  await page.getByRole("button", { name: "Save game", exact: true }).click();
  const save = page.getByRole("dialog", { name: "Save game" });
  await save.getByRole("button", { name: "Save", exact: true }).click();
  await expect(save).not.toBeVisible();
  await page
    .getByLabel("Main navigation")
    .getByRole("link", { name: "History", exact: true })
    .click();
  await page.getByRole("button", { name: "Unfinished", exact: true }).click();
  const row = page.locator(`[data-game-id="${board.attemptId}"]`);
  await expect(row).toHaveCount(1);
  page.once("dialog", (dialog) => dialog.dismiss());
  await row
    .getByRole("button", {
      name: "Permanently delete unfinished game",
      exact: true,
    })
    .click();
  await expect(row).toHaveCount(1);
  page.once("dialog", (dialog) => dialog.accept());
  await row
    .getByRole("button", {
      name: "Permanently delete unfinished game",
      exact: true,
    })
    .click();
  await expect(row).toHaveCount(0);
  await expect(
    page.getByText("Game and its saved progress permanently deleted.", {
      exact: true,
    }),
  ).toBeVisible();
  expect(
    (
      await request.get(
        `/api/v1/attempts/${board.attemptId}?editorSessionId=${editorSessionId}`,
      )
    ).status(),
  ).toBe(404);
  const saves = savedGamesSchema.parse(
    await (await request.get("/api/v1/saves")).json(),
  );
  expect(
    saves.some(
      (entry) => entry.id === board.attemptId || entry.id === "current",
    ),
  ).toBe(false);
  await page
    .getByLabel("Main navigation")
    .getByRole("link", { name: "New puzzle" })
    .click();
  await expect(
    page.getByRole("link", { name: "Return to saved game" }),
  ).toHaveCount(0);
});

test("unfinished leaderboard resumes a replaced game without exposing accuracy and removes completed games", async ({
  page,
  request,
}) => {
  const { board } = await openGame(page, request, 2, 1);
  const cell = board.givens.indexOf(0);
  const wrongValue = board.givens[1 - cell];
  await page.locator(".cell").nth(cell).focus();
  await page.keyboard.press(String(wrongValue));
  await expect(page.locator(".board-meta")).toContainText("PLAYING");
  await page
    .getByLabel("Main navigation")
    .getByRole("link", { name: "New puzzle" })
    .click();
  const { board: replacement } = await openGame(page, request, 2, 1);
  await page
    .getByLabel("Main navigation")
    .getByRole("link", { name: "History", exact: true })
    .click();
  await page.getByRole("button", { name: "Unfinished", exact: true }).click();
  const row = page.locator(`[data-game-id="${board.attemptId}"]`);
  await expect(row).toHaveCount(1);
  await expect(row).toContainText("1 / 1 filled · 100 %");
  await expect(
    page.locator(`[data-game-id="${replacement.attemptId}"]`),
  ).toHaveCount(0);
  await expect(
    page
      .locator(".unfinished-table th")
      .filter({ hasText: /accuracy|misses/i }),
  ).toHaveCount(0);
  await expect(page.getByText("Median accuracy", { exact: true })).toHaveCount(
    0,
  );
  await row.getByRole("button", { name: "Resume game", exact: true }).click();
  await expect(page).toHaveURL(/\/play$/);
  await expect(page.locator(".board-meta")).toContainText("SUSPENDED");
  await expect(
    page.locator(".cell").nth(cell).locator(".cell-value"),
  ).toHaveText(String(wrongValue));
  await page
    .getByLabel("Main navigation")
    .getByRole("link", { name: "History", exact: true })
    .click();
  await page.reload();
  await page.getByRole("button", { name: "Unfinished", exact: true }).click();
  await expect(row).toHaveCount(1);
  await row.getByRole("button", { name: "Resume game", exact: true }).click();
  await expect(page).toHaveURL(/\/play$/);
  await page.getByRole("button", { name: "Resume", exact: true }).click();
  await page.locator(".cell").nth(cell).focus();
  await page.keyboard.press(String(3 - wrongValue));
  await expect(
    page.getByRole("dialog", { name: "Well played!" }),
  ).toBeVisible();
  await page.keyboard.press("Escape");
  await page
    .getByLabel("Main navigation")
    .getByRole("link", { name: "History", exact: true })
    .click();
  await page.getByRole("button", { name: "Unfinished", exact: true }).click();
  await expect(row).toHaveCount(0);
});

test("puzzle codes preserve starting clues through saves, history and a fresh load", async ({
  page,
  request,
}) => {
  const { board, headers } = await openGame(page, request, 2, 1);
  const code = board.shareCode!;
  const clues = board.givens.filter(Boolean).length;
  const sharing = page.locator(".play-inspector .puzzle-share");
  await sharing.locator("summary").click();
  await expect(sharing.getByRole("textbox")).toHaveValue(code);
  await page.context().grantPermissions(["clipboard-read", "clipboard-write"]);
  await sharing.getByRole("button", { name: "Copy code" }).click();
  await expect(sharing.getByRole("status")).toHaveText("Code copied.");
  expect(await page.evaluate(() => navigator.clipboard.readText())).toBe(code);
  await page.getByRole("button", { name: "Save game", exact: true }).click();
  const saveDialog = page.getByRole("dialog", { name: "Save game" });
  await saveDialog.getByRole("button", { name: "Save", exact: true }).click();
  await expect(saveDialog).not.toBeVisible();
  await page
    .getByLabel("Main navigation")
    .getByRole("link", { name: "New puzzle" })
    .click();
  await page.getByRole("button", { name: "Load game", exact: true }).click();
  const manual = page.locator("li").filter({ hasText: "Manual save" });
  await expect(manual).toContainText(`Starting clues : ${clues}`);
  await manual.locator(".puzzle-share summary").click();
  await expect(manual.getByRole("textbox")).toHaveValue(code);
  expect(
    (
      await request.delete(`/api/v1/saves/${board.attemptId}`, { headers })
    ).ok(),
  ).toBe(true);
  await page.getByRole("link", { name: "Return to saved game" }).click();
  await page.getByRole("button", { name: "Resume", exact: true }).click();
  await expect(page.locator(".board-meta")).toContainText("READY");
  const cell = board.givens.indexOf(0);
  await page.locator(".cell").nth(cell).focus();
  await page.keyboard.press(String(3 - board.givens[1 - cell]));
  const win = page.getByRole("dialog", { name: "Well played!" });
  await expect(win).toBeVisible();
  await page.keyboard.press("Escape");
  await page
    .getByLabel("Main navigation")
    .getByRole("link", { name: "History", exact: true })
    .click();
  const result = page.locator(`[data-record-id="${board.attemptId}"]`);
  const clueColumn = await page
    .locator("thead th")
    .filter({ hasText: "Starting clues" })
    .evaluate((header) => (header as HTMLTableCellElement).cellIndex);
  await expect(result.getByRole("cell").nth(clueColumn)).toHaveText(
    String(clues),
  );
  await result.locator(".puzzle-share summary").click();
  await expect(result.getByRole("textbox")).toHaveValue(code);
  await page
    .getByLabel("Main navigation")
    .getByRole("link", { name: "New puzzle" })
    .click();
  await page.getByRole("button", { name: "Load game", exact: true }).click();
  await page.getByLabel("From a puzzle code").fill(code + "x");
  await page.getByRole("button", { name: "Load code", exact: true }).click();
  await expect(
    page.getByText("Invalid puzzle code", { exact: true }),
  ).toBeVisible();
  await page.getByLabel("From a puzzle code").fill(code);
  await page.getByRole("button", { name: "Load code", exact: true }).click();
  await expect(page).toHaveURL(/\/play$/);
  await expect(page.locator(".board-meta")).toContainText("READY");
  await expect(
    page.locator(".cell").nth(cell).locator(".cell-value"),
  ).toHaveCount(0);
  await page.locator(".play-inspector .puzzle-share summary").click();
  await expect(
    page.locator(".play-inspector .puzzle-share textarea"),
  ).toHaveValue(code);
  expect(
    await page.evaluate(() => sessionStorage.getItem("tiwanaku.attemptId")),
  ).not.toBe(board.attemptId);
});

test("manual and current saves restore the board, notes and player", async ({
  page,
  request,
}) => {
  const { board } = await openGame(page, request);
  const editable = board.givens
    .map((value, index) => (value === 0 ? index : -1))
    .filter((index) => index >= 0);
  const noteCell = page.locator(".cell").nth(editable[0]);
  const valueCell = page.locator(".cell").nth(editable[1]);
  await noteCell.hover();
  await page.mouse.wheel(0, -100);
  await expect(noteCell.locator(".wheel-note")).toHaveText("1");
  await page.getByRole("button", { name: "Save game", exact: true }).click();
  const dialog = page.getByRole("dialog", { name: "Save game" });
  await dialog.getByLabel("Player for this save").selectOption("__new__");
  await dialog.getByLabel("New player tag").fill("ABC");
  await dialog.getByRole("button", { name: "Add", exact: true }).click();
  await dialog.getByRole("button", { name: "Save", exact: true }).click();
  await expect(dialog).not.toBeVisible();
  await valueCell.focus();
  await page.keyboard.press("1");
  await expect(valueCell.locator(".cell-value")).toHaveText("1");
  await page
    .getByLabel("Main navigation")
    .getByRole("link", { name: "New puzzle", exact: true })
    .click();
  await page.getByRole("button", { name: "Load game", exact: true }).click();
  const current = page.locator("li").filter({ hasText: "Current (automatic)" });
  const manual = page.locator("li").filter({ hasText: "Manual save" });
  await expect(current).toContainText("ABC");
  await expect(manual).toContainText("ABC");
  await manual.getByRole("button", { name: "Load", exact: true }).click();
  await expect(page.locator(".board-meta")).toContainText("SUSPENDED");
  await expect(
    page.locator(".cell").nth(editable[0]).locator(".wheel-note"),
  ).toHaveText("1");
  await expect(
    page.locator(".cell").nth(editable[1]).locator(".cell-value"),
  ).toHaveCount(0);
  await page
    .getByLabel("Main navigation")
    .getByRole("link", { name: "New puzzle", exact: true })
    .click();
  await page.getByRole("button", { name: "Load game", exact: true }).click();
  page.once("dialog", (confirmation) => confirmation.accept());
  await page
    .locator("li")
    .filter({ hasText: "Manual save" })
    .getByRole("button", { name: "Delete", exact: true })
    .click();
  await expect(
    page.locator("li").filter({ hasText: "Manual save" }),
  ).toHaveCount(0);
  page.once("dialog", (confirmation) => confirmation.accept());
  await page
    .locator("li")
    .filter({ hasText: "Current (automatic)" })
    .getByRole("button", { name: "Delete", exact: true })
    .click();
  await expect(page.getByText("No saved games.")).toBeVisible();
  await expect(
    page.getByRole("link", { name: "Return to saved game" }),
  ).toHaveCount(0);
});

test("the selected player is attached when generating a puzzle", async ({
  page,
}) => {
  await page.goto("/setup");
  await page.getByLabel("Player for new puzzle").selectOption("__new__");
  await page.getByLabel("New player tag").fill("XYZ");
  await page.getByRole("button", { name: "Add", exact: true }).click();
  await page.getByLabel("BOARD", { exact: true }).selectOption("3x3");
  await page.getByRole("button", { name: /generate puzzle/i }).click();
  await expect(page).toHaveURL(/\/play$/);
  await page
    .getByLabel("Main navigation")
    .getByRole("link", { name: "New puzzle" })
    .click();
  await page.getByRole("button", { name: "Load game", exact: true }).click();
  await expect(
    page.locator("li").filter({ hasText: "Current (automatic)" }),
  ).toContainText("XYZ");
});

test("setup separates game shortcuts and adapts to desktop and mobile", async ({
  page,
}) => {
  await page.setViewportSize({ width: 1440, height: 900 });
  await page.goto("/setup");
  const panel = page.getByRole("region", { name: "New puzzle", exact: true });
  await expect(
    panel.getByRole("button", { name: /generate puzzle/i }),
  ).toBeEnabled();
  const settings = panel.locator(".setup-choices");
  const guide = panel.getByRole("complementary", {
    name: "About this difficulty",
  });
  const desktop = await panel.boundingBox();
  expect(desktop!.width).toBeGreaterThan(900);
  const settingsBox = await settings.boundingBox();
  const guideBox = await guide.boundingBox();
  expect(guideBox!.x).toBeGreaterThanOrEqual(
    settingsBox!.x + settingsBox!.width,
  );
  const shortcuts = panel.getByLabel("Game shortcuts");
  await expect(
    shortcuts.getByRole("button", { name: "Load game" }),
  ).toBeVisible();
  await expect(
    panel
      .locator(".generation-actions")
      .getByRole("button", { name: "Load game" }),
  ).toHaveCount(0);
  await page.setViewportSize({ width: 375, height: 812 });
  const mobileSettings = await settings.boundingBox();
  const mobileGuide = await guide.boundingBox();
  expect(mobileGuide!.y).toBeGreaterThanOrEqual(
    mobileSettings!.y + mobileSettings!.height,
  );
  expect(
    await page.evaluate(() => document.documentElement.scrollWidth),
  ).toBeLessThanOrEqual(375);
});

test("left/right board clicks cycle values and count clicks in the HUD", async ({
  page,
  request,
}) => {
  const { board } = await openGame(page, request, 3, 3);
  const cell = board.givens.indexOf(0);
  const target = page.locator(".cell").nth(cell);
  const regionId = board.regionIds[cell];
  const regionSize = board.regionIds.filter((id) => id === regionId).length;

  await expect(page.getByLabel("Total clicks")).toHaveText("0");
  await expect(page.locator(".hud")).toContainText("3 × 3");
  await expect(page.locator(".hud")).toContainText("Easy · max 5");
  await expect(page.getByText("Click accuracy", { exact: false })).toHaveCount(
    0,
  );
  await target.click();
  await expect(target.locator(".cell-value")).toHaveText("1");
  await expect(page.locator(".selected-region-boundary")).toBeVisible();
  await expect(page.locator(".selected-region")).toContainText(
    `REGION ${regionId + 1}`,
  );
  await expect(page.locator(".selected-region")).toContainText(
    `${regionSize} cells`,
  );
  await expect(page.getByLabel("Total clicks")).toHaveText("1");

  await target.click({ button: "right" });
  await expect(target.locator(".cell-value")).toHaveCount(0);
  await expect(page.getByLabel("Total clicks")).toHaveText("2");
});

test("wheel notes, cycling, history, pause/reload and replay are persisted", async ({
  page,
  request,
}) => {
  const { board, editorSessionId } = await openGame(page, request);
  const cell = board.givens.indexOf(0);
  const regionSize = board.regionIds.filter(
    (id) => id === board.regionIds[cell],
  ).length;
  const note = page.locator(".cell").nth(cell).locator(".wheel-note");
  await expect(page.getByLabel("Manual notes", { exact: false })).toHaveCount(
    0,
  );
  await page.locator(".cell").nth(cell).hover();
  await page.mouse.wheel(0, -100);
  await expect(note).toHaveText("1");
  await page.mouse.wheel(0, -100);
  await expect(note).toHaveText(regionSize > 1 ? "2" : "");
  await page.mouse.wheel(0, 100);
  await expect(note).toHaveText("1");
  await page.mouse.wheel(0, 100);
  await expect(note).toHaveCount(0);
  await page.mouse.wheel(0, 100);
  await expect(note).toHaveText(String(regionSize));
  await expect(page.getByLabel("Total clicks")).toHaveText("0");
  await page.reload();
  await expect(note).toHaveText(String(regionSize));
  await expect(page.locator(".board-meta")).toContainText("SUSPENDED");
  await page.getByRole("button", { name: "Resume", exact: true }).click();
  await expect(page.locator(".board-meta")).toContainText("READY");
  await expect(note).toHaveText(String(regionSize));
  await expect(page.getByLabel("Total clicks")).toHaveText("0");
  await expect(
    page.getByRole("button", { name: "Show candidates", exact: true }),
  ).toHaveCount(0);
  await page.locator(".cell").nth(cell).click();
  await expect(page.locator(".board-meta")).toContainText("PLAYING");
  await expect(page.locator(".cell").nth(cell)).toHaveText("1");
  await expect(note).toHaveCount(0);
  await page.getByRole("button", { name: "Undo", exact: true }).click();
  await dismissBusted(page, "Time travel detected");
  await expect(page.locator(".cell").nth(cell)).toHaveText("");
  await page.getByRole("button", { name: "Redo", exact: true }).click();
  await expect(page.locator(".cell").nth(cell)).toHaveText("1");
  await page.locator(".cell").nth(cell).click({ button: "right" });
  await expect(page.locator(".cell").nth(cell)).toHaveText("");
  await page.getByRole("button", { name: "Pause", exact: true }).click();
  await expect(page.locator(".board-meta")).toContainText("SUSPENDED");
  const stopped = await page.getByLabel("Active elapsed time").textContent();
  await page.reload();
  await expect(page.locator(".board-meta")).toContainText("SUSPENDED");
  await expect(page.getByLabel("Active elapsed time")).toHaveText(stopped!);
  await page.getByRole("button", { name: "Resume", exact: true }).click();
  await expect(page.locator(".board-meta")).toContainText("PLAYING");
  await page.getByRole("link", { name: "Settings", exact: true }).click();
  const saved = attemptSchema.parse(
    await (
      await request.get(
        `/api/v1/attempts/${board.attemptId}?editorSessionId=${editorSessionId}`,
      )
    ).json(),
  );
  expect(saved.status).toBe("SUSPENDED");
  expect(saved.progress.valueEntryCount).toBe(1);
  expect(saved.progress.candidateRequests).toBe(0);
  await page.getByRole("link", { name: "Play", exact: true }).click();
  page.once("dialog", (dialog) => dialog.accept());
  await page
    .getByRole("button", { name: "Restart this puzzle", exact: true })
    .click();
  await expect(page.locator(".board-meta")).toContainText("READY · REPLAY");
  const newId = await page.evaluate(() =>
    sessionStorage.getItem("tiwanaku.attemptId"),
  );
  expect(newId).not.toBe(board.attemptId);
  const replay = attemptSchema.parse(
    await (
      await request.get(
        `/api/v1/attempts/${newId}?editorSessionId=${editorSessionId}`,
      )
    ).json(),
  );
  expect(replay.values).toEqual(board.givens);
  expect(replay.progress.elapsedMillis).toBe(0);
  expect(replay.progress.notes.every((mask) => mask === 0)).toBe(true);
});

test("fullscreen undo groups cell edits and the minute clock runs while paused", async ({
  page,
  request,
}) => {
  await page.clock.install({ time: new Date(2026, 10, 26, 12, 34) });
  const { board } = await openGame(page, request, 3, 3);
  const cell = board.givens.findIndex(
    (value, index) =>
      value === 0 &&
      board.regionIds.filter((region) => region === board.regionIds[index])
        .length >= 3,
  );
  expect(cell).toBeGreaterThanOrEqual(0);
  const otherCell = board.givens.findIndex(
    (value, index) => value === 0 && index !== cell,
  );
  const target = page.locator(".cell").nth(cell);
  const other = page.locator(".cell").nth(otherCell);
  await page
    .getByRole("button", { name: "Fullscreen map", exact: true })
    .click();
  await expect(page.locator(".atlas-sheet")).toHaveClass(/map-fullscreen/);
  await expect(
    page.getByRole("button", { name: "Undo", exact: true }),
  ).toBeDisabled();
  await target.click();
  await expect(target.locator(".cell-value")).toHaveText("1");
  await target.click();
  await expect(target.locator(".cell-value")).toHaveText("2");
  await target.click();
  await expect(target.locator(".cell-value")).toHaveText("3");
  await other.click();
  await expect(other.locator(".cell-value")).toHaveText("1");
  await page.keyboard.press("Control+z");
  await dismissBusted(page, "Time travel detected");
  await expect(other.locator(".cell-value")).toHaveCount(0);
  await expect(target.locator(".cell-value")).toHaveText("3");
  await page.keyboard.press("Control+z");
  await expect(target.locator(".cell-value")).toHaveCount(0);
  await expect(page.getByLabel("Total clicks")).toHaveText("4");
  await page.keyboard.press("Control+Shift+z");
  await expect(target.locator(".cell-value")).toHaveText("3");
  await page.getByRole("button", { name: "Undo", exact: true }).click();
  await expect(target.locator(".cell-value")).toHaveCount(0);
  await expect(page.getByLabel("Total clicks")).toHaveText("4");
  await page.getByRole("button", { name: "Pause", exact: true }).click();
  await expect(
    page.getByRole("button", { name: "Undo", exact: true }),
  ).toBeDisabled();
  await expect(
    page.getByRole("button", { name: "Verify", exact: true }),
  ).toBeDisabled();
  const clock = page.getByLabel("Current local time");
  const before = await clock.textContent();
  const elapsed = await page.getByLabel("Active elapsed time").textContent();
  await expect(clock).toHaveText(/^\d{2}:\d{2}$/);
  await page.clock.fastForward(60_000);
  await expect(clock).not.toHaveText(before!);
  expect(
    await clock.evaluate(
      (element) =>
        element.textContent ===
        new Date(element.getAttribute("datetime")!).toLocaleTimeString([], {
          hour: "2-digit",
          minute: "2-digit",
          hour12: false,
        }),
    ),
  ).toBe(true);
  await expect(page.getByLabel("Active elapsed time")).toHaveText(elapsed!);
  await page
    .getByRole("button", { name: "Exit fullscreen", exact: true })
    .click();
});

test("fullscreen has a single compact toolbar without zoom or overview controls", async ({
  page,
  request,
}) => {
  await page.setViewportSize({ width: 1280, height: 800 });
  await openGame(page, request, 7, 5, "PENTAGON_CORNERS");
  await page
    .getByRole("button", { name: "Fullscreen map", exact: true })
    .click();
  await expect(page.locator(".atlas-sheet")).toHaveClass(/map-fullscreen/);
  await expect(page.getByLabel("Zoom in board", { exact: true })).toHaveCount(
    0,
  );
  await expect(page.getByLabel("Zoom out board", { exact: true })).toHaveCount(
    0,
  );
  await expect(
    page.getByRole("button", { name: /Fit overview|Readable size/ }),
  ).toHaveCount(0);
  const toolbar = page.locator(".viewport-controls");
  await expect(toolbar.locator("button")).toHaveCount(8);
  const fitsOnOneLine = () =>
    toolbar.evaluate((element) => {
      const boxes = Array.from(
        element.querySelectorAll("button, .hud > div"),
      ).map((item) => item.getBoundingClientRect());
      return (
        Math.max(...boxes.map((box) => box.top)) <
          Math.min(...boxes.map((box) => box.bottom)) &&
        element.scrollWidth <= element.clientWidth
      );
    });
  await expect.poll(fitsOnOneLine).toBe(true);
  await page.getByRole("button", { name: "Verify", exact: true }).click();
  await dismissBusted(page, "answer key");
  await expect(
    page
      .getByRole("status")
      .filter({ hasText: "All entered values are correct." }),
  ).toBeVisible();
  await expect.poll(fitsOnOneLine).toBe(true);
  await page
    .getByRole("button", { name: "Exit fullscreen", exact: true })
    .click();
  await expect(page.getByLabel("Zoom in board", { exact: true })).toBeVisible();
  await expect(
    page.getByLabel("Zoom out board", { exact: true }),
  ).toBeVisible();
});

test("normal map dimensions stay stable across scrollbar thresholds and zoom controls still work", async ({
  page,
  request,
}) => {
  await page.setViewportSize({ width: 900, height: 800 });
  await openGame(page, request, 9, 9);
  const viewport = page.getByLabel("Scrollable puzzle viewport", {
    exact: true,
  });
  const board = page.locator(".board");
  const initialViewport = await viewport.boundingBox();
  expect(initialViewport).not.toBeNull();
  const scrollbars: boolean[] = [];
  for (const name of [
    "Readable size",
    "Fit overview",
    "Zoom in board",
    "Zoom out board",
  ]) {
    const control = name.startsWith("Zoom")
      ? page.getByLabel(name, { exact: true })
      : page.getByRole("button", { name, exact: true });
    await control.click();
    const samples = await page.evaluate(async () => {
      const board = document.querySelector(".board")!;
      const viewport = document.querySelector(".board-viewport")!;
      const sizes: string[] = [];
      for (let frame = 0; frame < 30; frame++) {
        await new Promise(requestAnimationFrame);
        const bounds = board.getBoundingClientRect();
        sizes.push(
          `${bounds.width.toFixed(2)}:${bounds.height.toFixed(2)}:${viewport.clientWidth}`,
        );
      }
      return sizes;
    });
    expect(new Set(samples.slice(5)).size).toBe(1);
    expect((await viewport.boundingBox())!.height).toBeCloseTo(
      initialViewport!.height,
      1,
    );
    scrollbars.push(
      await viewport.evaluate(
        (element) => element.scrollHeight > element.clientHeight,
      ),
    );
  }
  expect(scrollbars.slice(2)).toEqual([true, false]);
  await expect(board).toBeVisible();
});

for (const shape of ["SQUARE", "HEXAGON"]) {
  test(`${shape} verifies entries without revealing answers and reuses animated outlines`, async ({
    page,
    request,
  }) => {
    const { board, editorSessionId } = await openGame(
      page,
      request,
      2,
      1,
      shape,
    );
    const cell = board.givens.indexOf(0);
    const target = page
      .locator(shape === "SQUARE" ? ".cell" : ".poly-cell")
      .nth(cell);
    const verify = page.getByRole("button", {
      name: "Verify",
      exact: true,
    });
    await verify.click();
    await dismissBusted(page, "answer key");
    await expect(
      page
        .getByRole("status")
        .filter({ hasText: "All entered values are correct." }),
    ).toBeVisible();
    await target.focus();
    await page.keyboard.press(String(board.givens[1 - cell]));
    await verify.click();
    const outline = page.locator(
      shape === "SQUARE" ? ".cell-conflict-outline" : ".poly-conflict-outline",
    );
    await expect(outline).toHaveCount(1);
    expect(
      await outline.evaluate(
        (element) => getComputedStyle(element).animationName,
      ),
    ).toBe("conflict-march");
    const checked = attemptSchema.parse(
      await (
        await request.get(
          `/api/v1/attempts/${board.attemptId}?editorSessionId=${editorSessionId}`,
        )
      ).json(),
    );
    expect(checked.progress.conflicts).toEqual([cell]);
    expect(checked.values).toEqual(
      board.givens.map((value, index) =>
        index === cell ? board.givens[1 - cell] : value,
      ),
    );
    expect(checked.progress.reveals).toBe(0);
    expect(checked.progress.candidates).toEqual([]);
    await target.focus();
    await page.keyboard.press("Delete");
    await expect(outline).toHaveCount(0);
    await verify.click();
    await expect(outline).toHaveCount(0);
    await expect(
      page
        .getByRole("status")
        .filter({ hasText: "All entered values are correct." }),
    ).toBeVisible();
  });
}

for (const shape of ["SQUARE", "HEXAGON"]) {
  test(`${shape} hints lock empty cells with permanent blue rings in fullscreen and saved games`, async ({
    page,
    request,
  }) => {
    const { board } = await openGame(page, request, 7, 5, shape);
    const cells = page.locator(shape === "SQUARE" ? ".cell" : ".poly-cell");
    const editable = board.givens.flatMap((value, cell) =>
      value === 0 ? [cell] : [],
    );
    expect(editable.length).toBeGreaterThan(2);
    await cells.nth(editable[0]).hover();
    await page.mouse.wheel(0, -100);
    await expect(page.locator(".wheel-note")).toHaveText("1");
    await cells.nth(editable[1]).focus();
    await page.keyboard.press("1");
    await expect(cells.nth(editable[1])).toHaveAttribute(
      "aria-label",
      /value 1/,
    );
    await page
      .getByRole("button", { name: "Fullscreen map", exact: true })
      .click();
    const sheet = page.locator(".map-fullscreen");
    await sheet
      .getByRole("button", { name: "Random hint", exact: true })
      .click();
    await dismissBusted(page, "fell from the sky");
    const hinted = page.locator(".hinted");
    await expect(hinted).toHaveCount(1);
    const hint = hinted.locator(".cell-value");
    const value = await hint.textContent();
    await expect(hint).toHaveCSS("border-top-color", "rgb(0, 71, 255)");
    const hintedCell = page.getByRole("button", { name: /fixed hint/ });
    await expect(hintedCell).toHaveCount(1);
    await sheet.getByRole("button", { name: "Undo", exact: true }).click();
    await expect(hint).toHaveText(value!);
    await hintedCell.click();
    await page.keyboard.press("Delete");
    await expect(hint).toHaveText(value!);
    await sheet
      .getByRole("button", { name: "Exit fullscreen", exact: true })
      .click();
    await expect(hint).toHaveText(value!);
    await page.getByRole("button", { name: "Save game", exact: true }).click();
    await page
      .getByRole("dialog", { name: "Save game" })
      .getByRole("button", { name: "Save", exact: true })
      .click();
    await expect(
      page.getByRole("dialog", { name: "Save game" }),
    ).not.toBeVisible();
    await page.reload();
    await expect(hint).toHaveText(value!);
    await expect(hint).toHaveCSS("border-top-color", "rgb(0, 71, 255)");
    // The reloaded save is already assisted, so verifying shows no new popup.
    await page.getByRole("button", { name: "Resume", exact: true }).click();
    await page.getByRole("button", { name: "Verify", exact: true }).click();
    await expect(
      page.getByRole("status").filter({ hasText: "correct" }),
    ).toBeVisible();
    await expect(page.getByRole("dialog", { name: "Busted!" })).toHaveCount(0);
  });
}

test("obvious shows wrong entries first, then frames a deducible cell in green with an explanation", async ({
  page,
  request,
}) => {
  const { board } = await openGame(page, request, 2, 1);
  const empty = board.givens.indexOf(0);
  const cell = page.locator(".cell").nth(empty);
  await cell.focus();
  await page.keyboard.press(String(board.givens[1 - empty]));
  await page.getByRole("button", { name: "Obvious hint", exact: true }).click();
  await expect(cell).toHaveClass(/conflict/);
  await expect(
    page.getByRole("status").filter({ hasText: "incorrect" }),
  ).toBeVisible();
  await expect(page.locator(".cell.obvious")).toHaveCount(0);
  await dismissBusted(page, "oracle");
  await page.keyboard.press("Delete");
  await page.getByRole("button", { name: "Obvious hint", exact: true }).click();
  await expect(cell).toHaveClass(/obvious/);
  await expect(cell.locator(".cell-obvious-outline")).toBeVisible();
  await expect(
    page
      .getByRole("status")
      .filter({ hasText: "Obvious: the green cell must be" }),
  ).toBeVisible();
});

test("hint victories go only to Hall of Shame while pure victories stay in Hall of Fame", async ({
  page,
  request,
}) => {
  const { board: pure } = await openGame(page, request, 2, 1);
  const empty = pure.givens.indexOf(0);
  await page.locator(".cell").nth(empty).focus();
  await page.keyboard.press(String(3 - pure.givens[1 - empty]));
  await expect(
    page.getByRole("dialog", { name: "Well played!" }),
  ).toBeVisible();
  await page.getByRole("button", { name: "New puzzle", exact: true }).click();
  const { board: assisted } = await openGame(page, request, 2, 1);
  await page.getByRole("button", { name: "Random hint", exact: true }).click();
  const busted = page.getByRole("dialog", { name: "Well played!" });
  await expect(busted).toContainText("Hall of Shame");
  await expect(busted).toContainText(
    "Busted! A tile fell from the sky. The gods will want credit for it.",
  );
  await expect(page.getByRole("dialog", { name: "Busted!" })).toHaveCount(0);
  await page.getByRole("button", { name: "New puzzle", exact: true }).click();
  await page.goto("/history");
  const pureRow = page.locator(`[data-record-id="${pure.attemptId}"]`);
  const assistedRow = page.locator(`[data-record-id="${assisted.attemptId}"]`);
  await expect(pureRow).toBeVisible();
  await expect(assistedRow).toHaveCount(0);
  await page
    .getByRole("button", { name: "Hall of Shame", exact: true })
    .click();
  await expect(assistedRow).toBeVisible();
  await expect(pureRow).toHaveCount(0);
  await page.getByLabel("Difficulty filter").selectOption("EASY");
  await expect(assistedRow).toBeVisible();
  await page.getByRole("button", { name: "All board", exact: true }).click();
  await expect(assistedRow).toBeVisible();
  await expect(pureRow).toBeVisible();
});

test("fullscreen exposes pause/resume and clearing notes persists without changing values", async ({
  page,
  request,
}) => {
  const { board } = await openGame(page, request);
  for (const cell of board.givens.flatMap((value, index) =>
    value === 0 ? [index] : [],
  )) {
    await page.locator(".cell").nth(cell).hover();
    await page.mouse.wheel(0, -100);
  }
  await expect(page.locator(".wheel-note")).not.toHaveCount(0);
  const values = await page.locator(".cell-value").allTextContents();
  await page.getByRole("button", { name: "Pause", exact: true }).click();
  await page
    .getByRole("button", { name: "Fullscreen map", exact: true })
    .click();
  await expect(page.locator(".atlas-sheet")).toHaveClass(/map-fullscreen/);
  await page
    .locator(".map-fullscreen")
    .getByRole("button", { name: "Resume", exact: true })
    .click();
  await expect(page.locator(".board-meta")).toContainText("READY");
  await page.evaluate(() => {
    const removeItem = Storage.prototype.removeItem;
    Storage.prototype.removeItem = function (key: string) {
      if (key.startsWith("tiwanaku.wheelNotes.")) {
        Storage.prototype.removeItem = removeItem;
        throw new DOMException("Browser storage is blocked", "SecurityError");
      }
      removeItem.call(this, key);
    };
  });
  await page
    .locator(".map-fullscreen")
    .getByRole("button", { name: "Clear notes", exact: true })
    .click();
  await expect(page.locator(".map-fullscreen [role=alert]")).toContainText(
    "Could not clear notes: Browser storage is blocked",
  );
  await expect(page.locator(".wheel-note")).not.toHaveCount(0);
  await page
    .locator(".map-fullscreen")
    .getByRole("button", { name: "Clear notes", exact: true })
    .click();
  await expect(page.locator(".wheel-note")).toHaveCount(0);
  await expect(page.locator(".map-fullscreen [role=alert]")).toHaveCount(0);
  expect(await page.locator(".cell-value").allTextContents()).toEqual(values);
  await expect(page.getByLabel("Total clicks")).toHaveText("0");
  await page
    .getByRole("button", { name: "Exit fullscreen", exact: true })
    .click();
  await page.reload();
  await expect(page.locator(".cell")).toHaveCount(9);
  await expect(page.locator(".wheel-note")).toHaveCount(0);
  await expect(
    page.getByRole("button", { name: "Clear notes", exact: true }),
  ).toBeDisabled();
});

test("hiding or blurring the browser keeps play and elapsed time running", async ({
  page,
  request,
}) => {
  const { board } = await openGame(page, request);
  const cell = board.givens.indexOf(0);
  await page.locator(".cell").nth(cell).focus();
  await page.keyboard.press("1");
  await expect(page.locator(".board-meta")).toContainText("PLAYING");
  const pauseRequests: string[] = [];
  page.on("request", (request) => {
    if (
      request.url().endsWith("/commands") &&
      request.postDataJSON()?.type === "PAUSE"
    )
      pauseRequests.push(request.url());
  });
  const before = await page.getByLabel("Active elapsed time").textContent();
  await page.evaluate(() => {
    Object.defineProperty(document, "hidden", {
      configurable: true,
      value: true,
    });
    document.dispatchEvent(new Event("visibilitychange"));
    window.dispatchEvent(new Event("blur"));
  });
  await expect(page.getByLabel("Active elapsed time")).not.toHaveText(before!);
  await expect(page.locator(".board-meta")).toContainText("PLAYING");
  expect(pauseRequests).toEqual([]);
  await page.evaluate(() => {
    Object.defineProperty(document, "hidden", {
      configurable: true,
      value: false,
    });
    document.dispatchEvent(new Event("visibilitychange"));
  });
  await expect(page.locator(".board-meta")).toContainText("PLAYING");
  await page.getByRole("button", { name: "Pause", exact: true }).click();
  await expect(page.locator(".board-meta")).toContainText("SUSPENDED");
  expect(pauseRequests).toHaveLength(1);
});

for (const shape of ["PENTAGON", "TRIANGLE", "HEXAGON"]) {
  test(`${shape} clues cannot be selected and note bounds stay inside their own polygons at every zoom`, async ({
    page,
    request,
  }) => {
    const { board } = await openGame(page, request, 3, 3, shape);
    const notes = Object.fromEntries(
      board.givens.flatMap((value, cell) => (value === 0 ? [[cell, 1]] : [])),
    );
    await page.evaluate(
      ({ id, notes }) =>
        localStorage.setItem(
          `tiwanaku.wheelNotes.${id}`,
          JSON.stringify(notes),
        ),
      { id: board.attemptId, notes },
    );
    await page.reload();
    await expect(page.locator(".wheel-note")).toHaveCount(
      Object.keys(notes).length,
    );
    const clue = page.locator(".poly-label.given .cell-value").first();
    expect(
      await clue.evaluate((element) => getComputedStyle(element).userSelect),
    ).toBe("none");
    const bounds = await clue.boundingBox();
    expect(bounds).not.toBeNull();
    await page.mouse.move(bounds!.x, bounds!.y + bounds!.height / 2);
    await page.mouse.down();
    await page.mouse.move(
      bounds!.x + bounds!.width,
      bounds!.y + bounds!.height / 2,
    );
    await page.mouse.up();
    expect(await page.evaluate(() => window.getSelection()?.toString())).toBe(
      "",
    );

    async function expectNotesInsideCells() {
      const contained = await page.locator(".wheel-note").evaluateAll(
        (elements, polygons) =>
          elements.map((element) => {
            const label = element.closest(".poly-label")!;
            const paths = Array.from(
              document.querySelectorAll<SVGPathElement>(".poly-cell"),
            );
            // Labels exist only for cells with a value or a note; match their center to the path.
            const labelRect = label.getBoundingClientRect();
            const center = new DOMPoint(
              labelRect.x + labelRect.width / 2,
              labelRect.y + labelRect.height / 2,
            );
            const cell = paths.findIndex((path) =>
              path.isPointInFill(
                center.matrixTransform(path.getScreenCTM()!.inverse()),
              ),
            );
            if (cell < 0) return false;
            const rect = element.getBoundingClientRect();
            const polygon = polygons[cell]!;
            const matrix = paths[cell].getScreenCTM()!.inverse();
            return [
              [rect.left, rect.top],
              [rect.right, rect.top],
              [rect.right, rect.bottom],
              [rect.left, rect.bottom],
            ].every(([x, y]) => {
              const point = new DOMPoint(x, y).matrixTransform(matrix);
              let sign = 0;
              for (let i = 0; i < polygon.length; i += 2) {
                const next = (i + 2) % polygon.length;
                const cross =
                  (polygon[next] - polygon[i]) * (point.y - polygon[i + 1]) -
                  (polygon[next + 1] - polygon[i + 1]) * (point.x - polygon[i]);
                if (Math.abs(cross) < 1e-6) continue;
                if (sign && Math.sign(cross) !== sign) return false;
                sign = Math.sign(cross);
              }
              return true;
            });
          }),
        board.cellPolygons!,
      );
      expect(contained.length).toBeGreaterThan(0);
      expect(contained.every(Boolean)).toBe(true);
    }
    await expectNotesInsideCells();
    await page
      .getByRole("button", { name: "Zoom in board", exact: true })
      .click();
    await expectNotesInsideCells();
    await page
      .getByRole("button", { name: "Fullscreen map", exact: true })
      .click();
    await expect(page.locator(".atlas-sheet")).toHaveClass(/map-fullscreen/);
    await expectNotesInsideCells();
    await page
      .getByRole("button", { name: "Exit fullscreen", exact: true })
      .click();
  });
}

for (const committed of [false, true]) {
  test(`keyboard completion reconciles a ${committed ? "committed" : "not received"} lost response`, async ({
    page,
    request,
  }) => {
    const { board } = await openGame(page, request, 2, 1);
    const cell = board.givens.indexOf(0);
    const answer = board.givens[1 - cell] === 1 ? 2 : 1;
    let original = "";
    await page.route(
      "**/api/v1/attempts/*/commands",
      async (route) => {
        original = route.request().postData()!;
        if (committed) expect((await route.fetch()).ok()).toBe(true);
        await route.abort();
      },
      { times: 1 },
    );
    await page.locator(".cell").nth(cell).focus();
    await page.keyboard.press(String(answer));
    await expect(
      page.getByText("SERVER DISCONNECTED", { exact: true }),
    ).toBeVisible();
    await page.getByRole("button", { name: "Reconnect", exact: true }).click();
    if (!committed) {
      await expect(page.locator(".board-meta")).toContainText("READY");
      let retried = "";
      await page.route(
        "**/api/v1/attempts/*/commands",
        async (route) => {
          retried = route.request().postData()!;
          await route.continue();
        },
        { times: 1 },
      );
      await page
        .getByRole("button", { name: "Resolve pending action", exact: false })
        .click();
      expect(retried).toBe(original);
    }
    await expect(page.locator(".completion")).toContainText("Result saved");
    const result = resultSchema.parse(
      await (
        await request.get(`/api/v1/attempts/${board.attemptId}/result`)
      ).json(),
    );
    expect(result.resultId).toBe(board.attemptId);
    expect(result.moveCount).toBe(1);
  });
}

test("touch taps cycle values to complete a real Java puzzle", async ({
  browser,
  request,
}) => {
  const context = await browser.newContext({
    baseURL: "http://localhost:18093",
    hasTouch: true,
    viewport: { width: 390, height: 844 },
  });
  const page = await context.newPage();
  try {
    const { board } = await openGame(page, request, 2, 1);
    const cell = board.givens.indexOf(0);
    const answer = board.givens[1 - cell] === 1 ? 2 : 1;
    const target = page.locator(".cell").nth(cell);
    for (let tap = 0; tap < answer; tap++) {
      await target.tap();
      await expect(target.locator(".cell-value")).toHaveText(String(tap + 1));
    }
    await expect(page.locator(".completion")).toContainText("Result saved");
    const win = page.getByRole("dialog", { name: "Well played!" });
    await expect(win).toBeVisible();
    await expect(win).toContainText(`${Math.round(100 / answer)}%`);
    await expect(win).toContainText(String(answer));
    await win.getByLabel("Player for this result").selectOption("__new__");
    await win.getByLabel("New player tag").fill("tap");
    await win.getByRole("button", { name: "Add", exact: true }).click();
    await expect(win.getByRole("status")).toHaveText("Result saved for TAP.");
    const history = await (await request.get("/api/v1/history")).json();
    expect(
      history.entries.find(
        (entry: { recordId: string }) => entry.recordId === board.attemptId,
      ).playerTag,
    ).toBe("TAP");
  } finally {
    await context.close();
  }
});

test("hexagon boards are generated from setup and played with left/right clicks", async ({
  page,
  request,
}) => {
  const original = settingsSnapshotSchema.parse(
    await (await request.get("/api/v1/settings")).json(),
  );
  try {
    await page.goto("/setup");
    await page
      .getByRole("combobox", { name: "BOARD", exact: true })
      .selectOption("4x4");
    await page
      .getByRole("combobox", { name: "TILES", exact: true })
      .selectOption("HEXAGON");
    await page.getByRole("button", { name: /generate/i }).click();
    await expect(page.locator(".poly-cell")).toHaveCount(16, {
      timeout: 30000,
    });
    await expect(page.locator(".cell")).toHaveCount(0);
    await expect(page.locator(".hud")).toContainText("4 × 4 · Hexagons");
    const open = page.locator(".poly-cell:not(.given)").first();
    const labels = page.locator(".poly-label .cell-value");
    const before = await labels.count();
    await open.click();
    await expect(open).toHaveClass(/selected/);
    await expect(page.locator(".selected-region-boundary")).toBeVisible();
    await expect(labels).toHaveCount(before + 1);
    await expect(page.getByLabel("Total clicks")).toHaveText("1");
    await open.click({ button: "right" });
    await expect(labels).toHaveCount(before);
    await expect(page.getByLabel("Total clicks")).toHaveText("2");
    // Setup choices are remembered as the defaults for the next visit.
    await page.goto("/setup");
    await page.reload();
    await expect(
      page.getByRole("combobox", { name: "BOARD", exact: true }),
    ).toHaveValue("4x4");
    await expect(
      page.getByRole("combobox", { name: "TILES", exact: true }),
    ).toHaveValue("HEXAGON");
  } finally {
    const latest = settingsSnapshotSchema.parse(
      await (await request.get("/api/v1/settings")).json(),
    );
    const bootstrap = bootstrapSchema.parse(
      await (await request.get("/api/v1/bootstrap")).json(),
    );
    await request.post("/api/v1/settings", {
      headers: {
        Origin: "http://localhost:18093",
        "X-Tiwanaku-Token": bootstrap.requestToken,
      },
      data: { revision: latest.revision, settings: original.settings },
    });
  }
});

test("a won hexagon game is recorded with its tile shape on the leaderboard", async ({
  page,
  request,
}) => {
  const { board } = await openGame(page, request, 2, 1, "HEXAGON");
  expect(board.cellPolygons).toHaveLength(2);
  expect(board.puzzleSettings?.shape).toBe("HEXAGON");
  const cell = board.givens.indexOf(0);
  expect(cell).toBeGreaterThanOrEqual(0);
  const answer = board.givens[1 - cell] === 1 ? 2 : 1;
  const target = page.locator(".poly-cell").nth(cell);
  for (let click = 0; click < answer; click++) await target.click();
  await expect(
    page.getByRole("dialog", { name: "Well played!" }),
  ).toContainText("Hexagons");
  await page.goto("/history");
  const row = page.locator(`tr[data-record-id="${board.attemptId}"]`);
  await expect(row).toContainText("Hexagons");
  await page.getByLabel("Tiles filter", { exact: true }).selectOption("SQUARE");
  await expect(row).toHaveCount(0);
  await page
    .getByLabel("Tiles filter", { exact: true })
    .selectOption("HEXAGON");
  await expect(row).toBeVisible();
});

test.describe("touch screens", () => {
  test.use({ hasTouch: true });

  test("notes mode turns taps and long presses into pencil notes", async ({
    page,
    request,
  }) => {
    const { board } = await openGame(page, request);
    expect(
      await page.evaluate(() => matchMedia("(any-pointer: coarse)").matches),
    ).toBe(true);
    const index = board.givens.indexOf(0);
    const cell = page.locator(".cell").nth(index);
    const note = cell.locator(".wheel-note");
    const mode = page.getByRole("button", { name: "Notes mode", exact: true });
    await expect(mode).toHaveAttribute("aria-pressed", "false");

    await mode.click();
    await expect(mode).toHaveAttribute("aria-pressed", "true");
    await cell.tap();
    await expect(note).toHaveText("1");
    await expect(cell.locator(".cell-value")).toHaveCount(0);
    await cell.dispatchEvent("contextmenu");
    await expect(note).toHaveCount(0);
    await expect(page.getByLabel("Total clicks")).toHaveText("0");

    await mode.click();
    await expect(mode).toHaveAttribute("aria-pressed", "false");
    await cell.tap();
    await expect(cell.locator(".cell-value")).toHaveText("1");
  });
});

test("notes mode button only appears on touch screens", async ({
  page,
  request,
}) => {
  await openGame(page, request);
  await expect(
    page.getByRole("button", { name: "Notes mode", exact: true }),
  ).toHaveCount(0);
});
