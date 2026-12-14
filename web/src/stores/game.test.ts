import { beforeEach, describe, expect, it, vi } from "vitest";
import { createPinia, setActivePinia } from "pinia";
import { useGameStore } from "./game";
import { initialProgress } from "../testFixtures";

const fixture = {
  attemptId: "5cdf1090-a740-4911-860f-d574709a6373",
  puzzleId: "7b823485-2e96-4849-bfb2-c890e4d8cce8",
  columns: 2,
  rows: 1,
  regionIds: [0, 0],
  givens: [0, 2],
  values: [0, 2],
  status: "READY",
  revision: 0,
  editorSessionId: "test-editor-session",
  editorLeaseExpiresAt: "2026-10-27T15:00:00Z",
  moveCount: 0,
  progress: initialProgress,
};
const bootstrap = {
  apiVersion: "v1",
  processInstanceId: "e715780e-1ceb-455e-a05a-de4805b76d03",
  requestToken: "test-token",
  maxCells: 240,
  maxRegionSize: 9,
};
const fetchMock = vi.fn<typeof fetch>();
function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((done) => {
    resolve = done;
  });
  return { promise, resolve };
}
beforeEach(() => {
  setActivePinia(createPinia());
  const storage = new Map([
    ["tiwanaku.editorSessionId", fixture.editorSessionId],
    ["tiwanaku.attemptId", fixture.attemptId],
  ]);
  vi.stubGlobal("sessionStorage", {
    getItem: (key: string) => storage.get(key) ?? null,
    setItem: (key: string, value: string) => storage.set(key, value),
    removeItem: (key: string) => storage.delete(key),
  });
  vi.stubGlobal("fetch", fetchMock);
  const notesStorage = new Map<string, string>();
  vi.stubGlobal("localStorage", {
    getItem: (key: string) => notesStorage.get(key) ?? null,
    setItem: (key: string, value: string) => notesStorage.set(key, value),
    removeItem: (key: string) => notesStorage.delete(key),
  });
  fetchMock.mockReset();
});
async function connectedStore() {
  fetchMock
    .mockResolvedValueOnce(Response.json(bootstrap))
    .mockResolvedValueOnce(Response.json(fixture));
  const game = useGameStore();
  await game.connect();
  game.selectedCell = 0;
  return game;
}

describe("Java-authoritative snapshot store", () => {
  it("resumes an unfinished snapshot and reconciles an uncertain load with the same request", async () => {
    const game = await connectedStore();
    fetchMock.mockResolvedValueOnce(
      Response.json({ detail: "Temporary failure" }, { status: 500 }),
    );
    expect(await game.loadUnfinishedGame(fixture.attemptId)).toBe(false);
    const originalBody = fetchMock.mock.calls[2][1]?.body;
    const path = `/api/v1/saves/unfinished/${fixture.attemptId}/load`;
    expect(fetchMock.mock.calls[2][0]).toBe(path);
    expect(game.outcomeUnknown).toBe(true);
    fetchMock
      .mockResolvedValueOnce(Response.json(bootstrap))
      .mockResolvedValueOnce(Response.json(fixture));
    await game.connect();
    expect(game.connected).toBe(true);
    expect(game.outcomeUnknown).toBe(true);
    const resumed = {
      ...fixture,
      attemptId: crypto.randomUUID(),
      status: "SUSPENDED",
    };
    fetchMock.mockResolvedValueOnce(Response.json(resumed));
    await game.resolvePending();
    expect(fetchMock.mock.calls.at(-1)?.[0]).toBe(path);
    expect(fetchMock.mock.calls.at(-1)?.[1]?.body).toBe(originalBody);
    expect(game.outcomeUnknown).toBe(false);
    expect(game.attempt?.attemptId).toBe(resumed.attemptId);
    expect(game.attempt?.status).toBe("SUSPENDED");
  });
  it("loads a shared starting board for the selected player through the recoverable creation flow", async () => {
    const game = await connectedStore();
    const attemptId = crypto.randomUUID();
    const shareCode = "TW1.payload.checksum";
    fetchMock.mockResolvedValueOnce(
      Response.json({ ...fixture, attemptId, shareCode, playerTag: "ABC" }),
    );
    expect(await game.loadFromCode(shareCode, "ABC")).toBe(true);
    expect(fetchMock.mock.calls[2][0]).toBe("/api/v1/attempts");
    expect(JSON.parse(String(fetchMock.mock.calls[2][1]?.body))).toMatchObject({
      shareCode,
      playerTag: "ABC",
      editorSessionId: fixture.editorSessionId,
    });
    expect(game.attempt?.shareCode).toBe(shareCode);
    expect(sessionStorage.getItem("tiwanaku.attemptId")).toBe(attemptId);
    expect(game.selectedCell).toBeUndefined();
  });

  it("keeps the current game and reports a rejected puzzle code", async () => {
    const game = await connectedStore();
    fetchMock.mockResolvedValueOnce(
      Response.json({ detail: "Invalid puzzle code" }, { status: 400 }),
    );
    expect(await game.loadFromCode("invalid-code", "")).toBe(false);
    expect(game.attempt?.attemptId).toBe(fixture.attemptId);
    expect(game.errorMessage).toContain("Invalid puzzle code");
    expect(game.outcomeUnknown).toBe(false);
  });
  it("requests hints without a selection and treats returned hints as fixed cells", async () => {
    const game = await connectedStore();
    game.selectedCell = undefined;
    fetchMock.mockResolvedValueOnce(
      Response.json({
        ...fixture,
        values: [1, 2],
        progress: { ...initialProgress, assisted: true, hintedCells: [0] },
      }),
    );
    await game.command("HINT");
    expect(JSON.parse(String(fetchMock.mock.calls[2][1]?.body))).toMatchObject({
      type: "HINT",
    });
    expect(game.attempt?.progress.assisted).toBe(true);
    game.selectedCell = 0;
    await game.enterValue(2);
    await game.command("TOGGLE_NOTE", 1);
    game.stepWheelNote(0, 1);
    expect(game.wheelNotes).toEqual({});
    expect(fetchMock).toHaveBeenCalledTimes(3);
  });

  it("clears scratch notes for the current puzzle and persists them", async () => {
    const key = `tiwanaku.wheelNotes.${fixture.attemptId}`;
    const otherKey = "tiwanaku.wheelNotes.other-puzzle";
    localStorage.setItem(key, JSON.stringify({ 0: 2 }));
    localStorage.setItem(otherKey, JSON.stringify({ 0: 1 }));
    const game = await connectedStore();
    expect(game.wheelNotes).toEqual({ 0: 2 });
    const values = [...game.attempt!.values];
    const revision = game.attempt!.revision;
    fetchMock.mockResolvedValueOnce(Response.json(fixture));
    game.clearWheelNotes();
    expect(game.wheelNotes).toEqual({});
    expect(localStorage.getItem(key)).toBeNull();
    expect(localStorage.getItem(otherKey)).toBe('{"0":1}');
    expect(game.attempt!.values).toEqual(values);
    expect(game.attempt!.revision).toBe(revision);
    await vi.waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(3));
    expect(JSON.parse(String(fetchMock.mock.calls[2][1]?.body))).toMatchObject({
      notes: [0, 0],
    });
  });

  it("retains displayed notes and reports failure when storage rejects clearing", async () => {
    const key = `tiwanaku.wheelNotes.${fixture.attemptId}`;
    localStorage.setItem(key, JSON.stringify({ 0: 2 }));
    const game = await connectedStore();
    vi.spyOn(localStorage, "removeItem").mockImplementationOnce(() => {
      throw new Error("Browser storage is blocked");
    });
    game.clearWheelNotes();
    expect(game.wheelNotes).toEqual({ 0: 2 });
    expect(localStorage.getItem(key)).toBe('{"0":2}');
    expect(game.errorMessage).toBe(
      "Could not clear notes: Browser storage is blocked",
    );
    expect(game.connected).toBe(true);
    expect(fetchMock).toHaveBeenCalledTimes(2);
  });

  it("proposes active play time and freezes paused/closed intervals", async () => {
    let now = 1_000;
    const timer = vi.spyOn(performance, "now").mockImplementation(() => now);
    try {
      const game = await connectedStore();
      game.playVisible = true;
      const playing = {
        ...fixture,
        status: "PLAYING",
        revision: 1,
        progress: { ...initialProgress, started: true },
      };
      fetchMock.mockResolvedValueOnce(Response.json(playing));
      await game.enterValue(1);
      const beforeHeartbeat = game.attempt;
      now += 5_000;
      fetchMock.mockResolvedValueOnce(
        Response.json({
          ...playing,
          progress: {
            ...playing.progress,
            elapsedMillis: 5_000,
            timingSequence: 1,
          },
        }),
      );
      await game.heartbeat();
      expect(game.attempt).toBe(beforeHeartbeat);
      expect(game.elapsedMillis).toBe(5_000);
      expect(
        JSON.parse(String(fetchMock.mock.calls.at(-1)?.[1]?.body)),
      ).toMatchObject({
        type: "HEARTBEAT",
        elapsedMillis: 5_000,
        timingSequence: 1,
      });
      now += 2_000;
      fetchMock.mockResolvedValueOnce(
        Response.json({
          ...playing,
          status: "SUSPENDED",
          revision: 2,
          progress: {
            ...playing.progress,
            elapsedMillis: 7_000,
            timingSequence: 2,
          },
        }),
      );
      await game.pause();
      expect(
        JSON.parse(String(fetchMock.mock.calls.at(-1)?.[1]?.body)),
      ).toMatchObject({
        type: "PAUSE",
        elapsedMillis: 7_000,
        timingSequence: 2,
      });
      now += 3600_000;
      game.tick();
      expect(game.elapsedMillis).toBe(7_000);
      fetchMock.mockResolvedValueOnce(
        Response.json({
          ...playing,
          revision: 3,
          progress: { ...playing.progress, elapsedMillis: 7_000 },
        }),
      );
      await game.resume();
      now += 2_000;
      game.tick();
      expect(game.elapsedMillis).toBe(9_000);
    } finally {
      timer.mockRestore();
    }
  });
  it("keeps the board editable during a background heartbeat and sends a move made meanwhile", async () => {
    const game = await connectedStore();
    game.playVisible = true;
    const playing = {
      ...fixture,
      status: "PLAYING",
      revision: 1,
      progress: { ...initialProgress, started: true },
    };
    fetchMock.mockResolvedValueOnce(Response.json(playing));
    await game.enterValue(1);
    const beat = deferred<Response>();
    fetchMock.mockReturnValueOnce(beat.promise);
    const heartbeat = game.heartbeat();
    expect(game.saving).toBe(false);
    expect(game.editable).toBe(true);
    fetchMock.mockResolvedValueOnce(
      Response.json({ ...playing, values: [1, 2], revision: 2, moveCount: 1 }),
    );
    const move = game.cycleValue(1);
    expect(fetchMock).toHaveBeenCalledTimes(4);
    beat.resolve(Response.json(playing));
    await Promise.all([heartbeat, move]);
    expect(fetchMock).toHaveBeenCalledTimes(5);
    expect(
      JSON.parse(String(fetchMock.mock.calls.at(-1)?.[1]?.body)),
    ).toMatchObject({ type: "CYCLE_VALUE", cellIndex: 0, expectedRevision: 1 });
    expect(game.attempt?.revision).toBe(2);
    expect(game.saving).toBe(false);
  });
  it("stops a pending move then sends exactly one pause without queued board input", async () => {
    const game = await connectedStore();
    game.playVisible = true;
    const response = deferred<Response>();
    fetchMock.mockReturnValueOnce(response.promise).mockResolvedValueOnce(
      Response.json({
        ...fixture,
        status: "SUSPENDED",
        revision: 2,
        progress: { ...initialProgress, started: true },
      }),
    );
    const move = game.enterValue(1);
    await game.pause();
    game.selectedCell = 1;
    await game.enterValue(2);
    expect(fetchMock).toHaveBeenCalledTimes(3);
    response.resolve(
      Response.json({
        ...fixture,
        status: "PLAYING",
        revision: 1,
        progress: { ...initialProgress, started: true },
      }),
    );
    await move;
    await vi.waitFor(() => expect(game.pending).toBe(false));
    expect(game.attempt?.status).toBe("SUSPENDED");
    expect(fetchMock).toHaveBeenCalledTimes(4);
    expect(JSON.parse(String(fetchMock.mock.calls[3]?.[1]?.body)).type).toBe(
      "PAUSE",
    );
  });
  it("does not recursively retry a definitively rejected pause", async () => {
    const game = await connectedStore();
    fetchMock.mockResolvedValueOnce(
      Response.json({ detail: "Invalid pause" }, { status: 400 }),
    );
    await game.pause();
    expect(fetchMock).toHaveBeenCalledTimes(3);
    expect(game.pending).toBe(false);
    expect(game.errorMessage).toBe("Invalid pause");
  });
  it("retains an unknown move payload across reconnect and retries only the identical ID", async () => {
    const game = await connectedStore();
    fetchMock.mockRejectedValueOnce(new TypeError("response lost"));
    await game.enterValue(1);
    const original = fetchMock.mock.calls[2]?.[1]?.body;
    expect(game.outcomeUnknown).toBe(true);
    fetchMock
      .mockResolvedValueOnce(Response.json(bootstrap))
      .mockResolvedValueOnce(
        Response.json({ detail: "No receipt" }, { status: 404 }),
      )
      .mockResolvedValueOnce(Response.json(fixture));
    await game.connect();
    expect(game.connected).toBe(true);
    expect(game.editable).toBe(false);
    fetchMock.mockResolvedValueOnce(
      Response.json({
        ...fixture,
        values: [1, 2],
        revision: 1,
        status: "COMPLETED",
      }),
    );
    await game.resolvePending();
    expect(fetchMock.mock.calls.at(-1)?.[1]?.body).toBe(original);
    expect(game.outcomeUnknown).toBe(false);
    expect(sessionStorage.getItem("tiwanaku.uncertainMutation")).toBeNull();
  });
  it("sends a click-cycle for a given clue but not an absent selection or reveal", async () => {
    const game = await connectedStore();
    game.selectedCell = undefined;
    await game.cycleValue(1);
    expect(fetchMock).toHaveBeenCalledTimes(2);
    game.selectedCell = 1;
    fetchMock.mockResolvedValueOnce(Response.json(fixture));
    await game.cycleValue(-1);
    expect(fetchMock).toHaveBeenCalledTimes(3);
    expect(
      JSON.parse(fetchMock.mock.calls[2][1]?.body as string),
    ).toMatchObject({
      type: "CYCLE_VALUE",
      cellIndex: 1,
      value: -1,
    });
    await game.command("REVEAL");
    expect(fetchMock).toHaveBeenCalledTimes(3);
  });
  it("reports a missing saved game without deleting its pointer or blocking new generation", async () => {
    fetchMock
      .mockResolvedValueOnce(Response.json(bootstrap))
      .mockResolvedValueOnce(
        Response.json({ detail: "Attempt not found" }, { status: 404 }),
      );
    const game = useGameStore();
    await game.connect();
    expect(game.connected).toBe(true);
    expect(game.attempt).toBeUndefined();
    expect(game.errorMessage).toContain("no data was deleted");
    expect(sessionStorage.getItem("tiwanaku.attemptId")).toBe(
      fixture.attemptId,
    );
  });
  it("reconciles a conflict without replaying or queueing the rejected move", async () => {
    const game = await connectedStore();
    fetchMock
      .mockResolvedValueOnce(
        Response.json(
          { detail: "The attempt revision changed" },
          { status: 409 },
        ),
      )
      .mockResolvedValueOnce(Response.json({ ...fixture, revision: 1 }));
    await game.enterValue(1);
    expect(game.attempt?.revision).toBe(1);
    expect(game.errorMessage).toBe("The attempt revision changed");
    expect(game.statusMessage).toContain("retry your move");
    expect(fetchMock).toHaveBeenCalledTimes(4);
    expect(game.attempt?.values).toEqual(fixture.values);
  });
  it("retains the saved board when generation fails", async () => {
    const game = await connectedStore();
    fetchMock.mockResolvedValueOnce(
      Response.json({
        jobId: crypto.randomUUID(),
        status: "EXHAUSTED",
        termination: "EXHAUSTED",
        error: null,
        elapsedMillis: 10,
        visitedNodes: 1,
      }),
    );
    expect(await game.startPuzzle()).toBe(false);
    expect(game.attempt?.attemptId).toBe(fixture.attemptId);
    expect(game.statusMessage).toContain("previous game is unchanged");
    expect(game.errorMessage).toContain("EXHAUSTED");
    expect(game.pending).toBe(false);
  });
  it("permits one mutation and drops additional input rather than queuing it", async () => {
    const game = await connectedStore();
    const response = deferred<Response>();
    fetchMock.mockReturnValueOnce(response.promise);
    const first = game.enterValue(1);
    await game.enterValue(1);
    expect(fetchMock).toHaveBeenCalledTimes(3);
    expect(game.attempt?.revision).toBe(0);
    response.resolve(
      Response.json({
        ...fixture,
        values: [1, 2],
        revision: 1,
        moveCount: 1,
        status: "COMPLETED",
      }),
    );
    await first;
    expect(game.attempt?.revision).toBe(1);
    expect(game.pending).toBe(false);
  });
  it("does not apply an old poll response over an accepted command", async () => {
    const game = await connectedStore();
    const stale = deferred<Response>();
    fetchMock
      .mockResolvedValueOnce(Response.json(bootstrap))
      .mockReturnValueOnce(stale.promise);
    const poll = game.refreshAttempt();
    await vi.waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(4));
    fetchMock.mockResolvedValueOnce(
      Response.json({
        ...fixture,
        values: [1, 2],
        revision: 1,
        moveCount: 1,
        status: "COMPLETED",
      }),
    );
    await game.enterValue(1);
    stale.resolve(Response.json(fixture));
    await poll;
    expect(game.attempt?.revision).toBe(1);
  });
  it("blocks offline edits and reconnects using a fresh token and server snapshot", async () => {
    const game = await connectedStore();
    fetchMock.mockRejectedValueOnce(new TypeError("Failed to fetch"));
    await game.enterValue(1);
    expect(game.connected).toBe(false);
    const count = fetchMock.mock.calls.length;
    await game.enterValue(1);
    expect(fetchMock).toHaveBeenCalledTimes(count);
    fetchMock
      .mockResolvedValueOnce(
        Response.json({ ...bootstrap, requestToken: "new-token" }),
      )
      .mockResolvedValueOnce(
        Response.json({
          ...fixture,
          values: [1, 2],
          revision: 1,
          moveCount: 1,
          status: "COMPLETED",
        }),
      )
      .mockResolvedValueOnce(
        Response.json({
          ...fixture,
          values: [1, 2],
          revision: 1,
          moveCount: 1,
          status: "COMPLETED",
        }),
      );
    await game.connect();
    expect(game.connected).toBe(true);
    expect(game.attempt?.revision).toBe(1);
    const init = fetchMock.mock.calls.at(-1)?.[1];
    expect(new Headers(init?.headers).get("X-Tiwanaku-Token")).toBe(
      "new-token",
    );
  });
  it("blocks editing when the running process or API version changes", async () => {
    const game = await connectedStore();
    fetchMock.mockResolvedValueOnce(
      Response.json({ ...bootstrap, processInstanceId: crypto.randomUUID() }),
    );
    await game.refreshAttempt();
    expect(game.connected).toBe(false);
    fetchMock.mockResolvedValueOnce(
      Response.json({ ...bootstrap, apiVersion: "v2" }),
    );
    await game.connect();
    expect(game.connected).toBe(false);
    expect(game.errorMessage).toContain("incompatible");
  });
});
