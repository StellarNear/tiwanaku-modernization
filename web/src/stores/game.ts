import { computed, ref, watch } from "vue";
import { defineStore } from "pinia";
import { t } from "../i18n";
import {
  attemptSchema,
  commandSchema,
  ContractError,
  creationSchema,
  generationSchema,
  HttpError,
  jobSchema,
  jsonBody,
  loadBootstrap,
  request,
  saveLoadSchema,
  savedGamesSchema,
} from "../api";
import type {
  AttemptSnapshot,
  Bootstrap,
  GenerationJob,
  TileShape,
} from "../api";
import type { CommandType } from "../api";

const sessionKey = "tiwanaku.editorSessionId";
const attemptKey = "tiwanaku.attemptId";
const uncertainKey = "tiwanaku.uncertainMutation";

export const useGameStore = defineStore("game", () => {
  const editorSessionId =
    sessionStorage.getItem(sessionKey) ?? crypto.randomUUID();
  sessionStorage.setItem(sessionKey, editorSessionId);
  const bootstrap = ref<Bootstrap>();
  const attempt = ref<AttemptSnapshot>();
  const wheelNotes = ref<Record<number, number>>({});
  const wheelNotesKey = (id: string) => `tiwanaku.wheelNotes.${id}`;
  const notesStore: Storage | undefined =
    typeof localStorage === "undefined" ? undefined : localStorage;
  watch(
    [() => attempt.value?.attemptId, () => attempt.value?.status],
    ([id, status]) => {
      if (!id) {
        wheelNotes.value = {};
      } else if (status === "COMPLETED") {
        notesStore?.removeItem(wheelNotesKey(id));
        wheelNotes.value = {};
      } else {
        try {
          const serverNotes = attempt.value?.wheelNotes;
          const saved: Record<string, unknown> = serverNotes
            ? Object.fromEntries(
                serverNotes.map((value, cell) => [cell, value]),
              )
            : JSON.parse(notesStore?.getItem(wheelNotesKey(id)) ?? "{}");
          wheelNotes.value = Object.fromEntries(
            Object.entries(saved).filter(
              ([cell, value]) =>
                Number.isInteger(Number(cell)) &&
                Number.isInteger(value) &&
                (value as number) > 0 &&
                (value as number) <= 9,
            ),
          ) as Record<number, number>;
        } catch {
          wheelNotes.value = {};
        }
      }
    },
  );
  let notesWrite: Promise<boolean> | undefined;
  let notesFailed = false;
  function persistWheelNotes(
    id: string,
    notes: Record<number, number>,
    cells: number,
  ) {
    const values = Array.from({ length: cells }, (_, cell) => notes[cell] ?? 0);
    const queued = (notesWrite ?? Promise.resolve(true)).then(async () => {
      if (!bootstrap.value || !connected.value) {
        errorMessage.value = t("store.notesSaveFailed");
        return false;
      }
      try {
        await request(
          bootstrap.value,
          `/api/v1/saves/attempts/${id}/wheel-notes`,
          attemptSchema,
          {
            method: "POST",
            body: JSON.stringify({ editorSessionId, notes: values }),
          },
        );
        return true;
      } catch (error) {
        report(error);
        return false;
      }
    });
    const tracked = queued.then((success) => {
      notesFailed = !success;
      if (notesWrite === tracked) notesWrite = undefined;
      return success;
    });
    notesWrite = tracked;
    return tracked;
  }
  function saveWheelNotes(next: Record<number, number>) {
    const current = attempt.value;
    const id = current?.attemptId;
    if (id) {
      if (Object.keys(next).length)
        notesStore?.setItem(wheelNotesKey(id), JSON.stringify(next));
      else notesStore?.removeItem(wheelNotesKey(id));
    }
    wheelNotes.value = next;
    if (id && current) void persistWheelNotes(id, next, current.values.length);
  }
  /** Wheel up counts 1, 2, … region size, then clears; wheel down counts backwards like right-click. */
  function stepWheelNote(cell: number, direction: 1 | -1) {
    const current = attempt.value;
    if (
      !current ||
      current.givens[cell] !== 0 ||
      current.progress.hintedCells.includes(cell) ||
      current.status === "COMPLETED"
    )
      return;
    const size = current.regionIds.filter(
      (region) => region === current.regionIds[cell],
    ).length;
    const value = wheelNotes.value[cell] ?? 0;
    const next =
      direction > 0 ? (value + 1) % (size + 1) : value === 0 ? size : value - 1;
    const notes = { ...wheelNotes.value };
    if (next) notes[cell] = next;
    else delete notes[cell];
    saveWheelNotes(notes);
  }
  function clearWheelNote(cell: number | undefined) {
    if (cell === undefined || !(cell in wheelNotes.value)) return;
    const notes = { ...wheelNotes.value };
    delete notes[cell];
    saveWheelNotes(notes);
  }
  function clearWheelNotes() {
    errorMessage.value = "";
    try {
      saveWheelNotes({});
    } catch (error) {
      errorMessage.value =
        error instanceof Error
          ? t("store.notesClearFailedWith", { message: error.message })
          : t("store.notesClearFailed");
    }
  }
  const job = ref<GenerationJob>();
  const selectedCell = ref<number>();
  const preset = ref("7x5");
  const maxRegionSize = ref(5);
  const difficulty = ref("MEDIUM");
  const shape = ref<TileShape>("SQUARE");
  const playerTag = ref("");
  const statusMessage = ref(t("store.connectPrompt"));
  const errorMessage = ref("");
  const connected = ref(false);
  const connecting = ref(false);
  const pending = ref(false);
  const saving = ref(false);
  const cancelling = ref(false);
  const noteMode = ref(false);
  const playVisible = ref(false);
  const pauseRequested = ref(false);
  const outcomeUnknown = ref(false);
  const clockTick = ref(0);
  let localElapsed = 0;
  let localStartedAt: number | undefined;
  let timingSequence = 0;
  let uncertain: { path: string; body: string } | undefined;
  let epoch = 0;
  let refreshing = false;
  let heartbeatInFlight: Promise<void> | undefined;
  const ownsEditor = computed(
    () => attempt.value?.editorSessionId === editorSessionId,
  );
  const selectedValue = computed(
    () => attempt.value?.values[selectedCell.value ?? -1] ?? 0,
  );
  const maxEntry = computed(() => {
    const current = attempt.value;
    if (!current || selectedCell.value === undefined) return 0;
    return current.regionIds.filter(
      (id) => id === current.regionIds[selectedCell.value ?? -1],
    ).length;
  });
  const editable = computed(
    () =>
      connected.value &&
      ownsEditor.value &&
      !pauseRequested.value &&
      !outcomeUnknown.value &&
      ["READY", "PLAYING"].includes(attempt.value?.status ?? ""),
  );
  const elapsedMillis = computed(() => {
    void clockTick.value;
    return Math.floor(
      localElapsed +
        (localStartedAt === undefined ? 0 : performance.now() - localStartedAt),
    );
  });
  function tick() {
    clockTick.value++;
  }
  function stopClock() {
    if (localStartedAt !== undefined)
      localElapsed += Math.max(0, performance.now() - localStartedAt);
    localStartedAt = undefined;
    tick();
  }
  function adopt(snapshot: AttemptSnapshot, resetClock = false) {
    const previous = attempt.value;
    attempt.value = snapshot;
    playerTag.value = snapshot.playerTag ?? "";
    timingSequence = Math.max(timingSequence, snapshot.progress.timingSequence);
    if (
      resetClock ||
      previous?.attemptId !== snapshot.attemptId ||
      snapshot.status !== "PLAYING"
    ) {
      localStartedAt = undefined;
      localElapsed = snapshot.progress.elapsedMillis;
      timingSequence = snapshot.progress.timingSequence;
    }
    if (
      localStartedAt === undefined &&
      snapshot.status === "PLAYING" &&
      connected.value &&
      playVisible.value &&
      !pauseRequested.value &&
      !pending.value
    ) {
      localStartedAt = performance.now();
    }
    tick();
  }
  function clearUncertain() {
    uncertain = undefined;
    outcomeUnknown.value = false;
    sessionStorage.removeItem(uncertainKey);
  }
  async function mutate(path: string, body: string) {
    if (!bootstrap.value) throw new Error(t("store.connectFirst"));
    uncertain = { path, body };
    sessionStorage.setItem(uncertainKey, JSON.stringify(uncertain));
    try {
      const snapshot = await request(bootstrap.value, path, attemptSchema, {
        method: "POST",
        body,
        // A shared board can spend up to 30 seconds verifying uniqueness on a slow tablet.
        signal:
          path === "/api/v1/attempts" ? AbortSignal.timeout(45_000) : undefined,
      });
      clearUncertain();
      return snapshot;
    } catch (error) {
      if (error instanceof HttpError && error.status < 500) {
        clearUncertain();
      } else {
        outcomeUnknown.value = true;
        connected.value = false;
        stopClock();
      }
      throw error;
    }
  }

  function report(error: unknown) {
    errorMessage.value =
      error instanceof Error ? error.message : t("store.unexpected");
    if (
      error instanceof TypeError ||
      error instanceof DOMException ||
      (error instanceof HttpError && error.status === 403) ||
      error instanceof ContractError
    ) {
      connected.value = false;
      stopClock();
      statusMessage.value = t("store.editsPaused");
    }
  }

  async function loadAttempt(id: string) {
    if (!bootstrap.value) throw new Error(t("store.connectFirst"));
    return request(
      bootstrap.value,
      `/api/v1/attempts/${id}?editorSessionId=${encodeURIComponent(editorSessionId)}`,
      attemptSchema,
    );
  }

  async function connect() {
    if (connecting.value || pending.value) return;
    connecting.value = true;
    connected.value = false;
    errorMessage.value = "";
    const currentEpoch = ++epoch;
    try {
      const next = await loadBootstrap();
      if (currentEpoch !== epoch) return;
      bootstrap.value = next;
      const savedMutation = sessionStorage.getItem(uncertainKey);
      if (savedMutation) {
        const parsed: unknown = JSON.parse(savedMutation);
        if (
          typeof parsed !== "object" ||
          parsed === null ||
          !("path" in parsed) ||
          !("body" in parsed) ||
          typeof parsed.path !== "string" ||
          typeof parsed.body !== "string"
        ) {
          throw new ContractError(t("store.pendingMetadataInvalid"));
        }
        const payload: unknown = JSON.parse(parsed.body);
        const match = /^\/api\/v1\/attempts\/([a-f0-9-]{36})\/commands$/.exec(
          parsed.path,
        );
        if (match) {
          const command = commandSchema.parse(payload);
          uncertain = { path: parsed.path, body: parsed.body };
          try {
            const resolved = await request(
              next,
              `${parsed.path}/${encodeURIComponent(command.commandId)}?editorSessionId=${encodeURIComponent(editorSessionId)}`,
              attemptSchema,
            );
            sessionStorage.setItem(attemptKey, resolved.attemptId);
            clearUncertain();
          } catch (error) {
            if (!(error instanceof HttpError) || error.status !== 404)
              throw error;
            outcomeUnknown.value = true;
          }
        } else if (parsed.path === "/api/v1/attempts") {
          creationSchema.parse(payload);
          uncertain = { path: parsed.path, body: parsed.body };
          outcomeUnknown.value = true;
        } else if (
          /^\/api\/v1\/saves\/(?:current|[a-f0-9-]{36}|unfinished\/[a-f0-9-]{36})\/load$/.test(
            parsed.path,
          )
        ) {
          saveLoadSchema.parse(payload);
          uncertain = { path: parsed.path, body: parsed.body };
          outcomeUnknown.value = true;
        } else {
          throw new ContractError(t("store.pendingPathInvalid"));
        }
      }
      const savedId = sessionStorage.getItem(attemptKey);
      let snapshot: AttemptSnapshot | undefined;
      if (savedId) {
        try {
          snapshot = await loadAttempt(savedId);
        } catch (error) {
          if (!(error instanceof HttpError) || error.status !== 404)
            throw error;
          errorMessage.value = t("store.savedGameMissing");
        }
      }
      if (currentEpoch !== epoch) return;
      if (
        snapshot?.status === "PLAYING" &&
        snapshot.editorSessionId === editorSessionId &&
        !outcomeUnknown.value
      ) {
        snapshot = await mutate(
          `/api/v1/attempts/${snapshot.attemptId}/commands`,
          jsonBody(commandSchema, {
            commandId: crypto.randomUUID(),
            expectedRevision: snapshot.revision,
            editorSessionId,
            type: "PAUSE",
          }),
        );
      }
      selectedCell.value = undefined;
      connected.value = true;
      pauseRequested.value = false;
      if (snapshot) adopt(snapshot, true);
      else attempt.value = undefined;
      statusMessage.value = snapshot
        ? t("store.restored")
        : t("store.connectedStart");
      if (outcomeUnknown.value) statusMessage.value = t("store.outcomeUnknown");
    } catch (error) {
      report(error);
      statusMessage.value = t("store.reconnectFailed");
    } finally {
      connecting.value = false;
    }
  }

  async function refreshAttempt() {
    if (!connected.value || pending.value || connecting.value || refreshing)
      return;
    refreshing = true;
    const currentEpoch = epoch;
    const current = attempt.value;
    try {
      const instance = await loadBootstrap();
      if (currentEpoch !== epoch) return;
      if (instance.processInstanceId !== bootstrap.value?.processInstanceId) {
        connected.value = false;
        stopClock();
        statusMessage.value = t("store.serverRestarted");
        return;
      }
      if (!current) return;
      const snapshot = await loadAttempt(current.attemptId);
      if (
        currentEpoch === epoch &&
        attempt.value?.attemptId === snapshot.attemptId &&
        snapshot.revision >= attempt.value.revision
      ) {
        adopt(snapshot);
      }
    } catch (error) {
      if (currentEpoch === epoch) report(error);
    } finally {
      refreshing = false;
    }
  }

  async function startPuzzle(player = playerTag.value): Promise<boolean> {
    if (
      !connected.value ||
      pending.value ||
      outcomeUnknown.value ||
      !bootstrap.value
    )
      return false;
    pending.value = true;
    ++epoch;
    errorMessage.value = "";
    try {
      const [columns, rows] = preset.value.split("x").map(Number);
      job.value = await request(
        bootstrap.value,
        "/api/v1/generation-jobs",
        jobSchema,
        {
          method: "POST",
          body: jsonBody(generationSchema, {
            columns,
            rows,
            maxRegionSize: maxRegionSize.value,
            difficulty: difficulty.value,
            seed: crypto.getRandomValues(new Uint32Array(1))[0],
            shape: shape.value,
          }),
        },
      );
      while (["QUEUED", "CANCELLING"].includes(job.value.status)) {
        statusMessage.value = t("store.generating");
        await new Promise((resolve) => setTimeout(resolve, 250));
        job.value = await request(
          bootstrap.value,
          `/api/v1/generation-jobs/${job.value.jobId}`,
          jobSchema,
        );
      }
      if (job.value.status === "CANCELLED") {
        statusMessage.value = t("store.generationCancelled");
        return false;
      }
      if (job.value.status !== "GENERATED") {
        throw new Error(
          job.value.error ??
            t("store.generationEnded", {
              status: job.value.status,
              termination: job.value.termination,
            }),
        );
      }
      const created = await mutate(
        "/api/v1/attempts",
        jsonBody(creationSchema, {
          requestId: crypto.randomUUID(),
          generationJobId: job.value.jobId,
          editorSessionId,
          playerTag: player,
        }),
      );
      adopt(created, true);
      sessionStorage.setItem(attemptKey, created.attemptId);
      selectedCell.value = undefined;
      statusMessage.value = t("store.puzzleSaved");
      return true;
    } catch (error) {
      report(error);
      if (connected.value) statusMessage.value = t("store.generationFailed");
      return false;
    } finally {
      pending.value = false;
      job.value = undefined;
    }
  }

  async function cancelGeneration() {
    if (!bootstrap.value || !job.value || cancelling.value) return;
    cancelling.value = true;
    try {
      // The polling request remains authoritative; a late DELETE response must not replace a terminal job.
      await request(
        bootstrap.value,
        `/api/v1/generation-jobs/${job.value.jobId}`,
        jobSchema,
        { method: "DELETE" },
      );
    } catch (error) {
      report(error);
    } finally {
      cancelling.value = false;
    }
  }

  async function command(type: CommandType, value?: number) {
    const cell = selectedCell.value;
    if ((notesWrite && !(await notesWrite)) || notesFailed) {
      const current = attempt.value;
      if (
        !current ||
        !(await persistWheelNotes(
          current.attemptId,
          wheelNotes.value,
          current.values.length,
        ))
      )
        return;
    }
    if (type === "HEARTBEAT") {
      if (heartbeatInFlight) return heartbeatInFlight;
      const run = runCommand(type, value, cell);
      heartbeatInFlight = run.finally(() => {
        heartbeatInFlight = undefined;
      });
      return heartbeatInFlight;
    }
    // A background heartbeat must not swallow the player's click.
    if (heartbeatInFlight) await heartbeatInFlight;
    return runCommand(type, value, cell);
  }

  async function runCommand(
    type: CommandType,
    value: number | undefined,
    cell: number | undefined,
  ) {
    const current = attempt.value;
    if (
      !connected.value ||
      pending.value ||
      outcomeUnknown.value ||
      !bootstrap.value ||
      !current
    )
      return;
    if (type !== "TAKEOVER" && !ownsEditor.value) return;
    if (
      !["TAKEOVER", "RESUME", "PAUSE", "HEARTBEAT"].includes(type) &&
      !editable.value
    )
      return;
    if (
      ["SET_VALUE", "TOGGLE_NOTE", "CANDIDATES", "REVEAL"].includes(type) &&
      (cell === undefined ||
        current.givens[cell] !== 0 ||
        current.progress.hintedCells.includes(cell))
    )
      return;
    if (
      type === "SET_VALUE" &&
      (!ownsEditor.value ||
        cell === undefined ||
        current.givens[cell] !== 0 ||
        current.progress.hintedCells.includes(cell) ||
        current.status === "COMPLETED" ||
        current.values[cell] === value)
    )
      return;
    pending.value = true;
    const heartbeat = type === "HEARTBEAT";
    if (!heartbeat) {
      saving.value = true;
      stopClock();
    }
    const proposal =
      current.status === "PLAYING" && type !== "TAKEOVER"
        ? {
            timingSequence: ++timingSequence,
            elapsedMillis: heartbeat
              ? Math.floor(elapsedMillis.value)
              : Math.floor(localElapsed),
          }
        : {};
    ++epoch;
    errorMessage.value = "";
    try {
      const snapshot = await mutate(
        `/api/v1/attempts/${current.attemptId}/commands`,
        jsonBody(commandSchema, {
          commandId: crypto.randomUUID(),
          expectedRevision: current.revision,
          editorSessionId,
          type,
          ...proposal,
          ...([
            "SET_VALUE",
            "CYCLE_VALUE",
            "TOGGLE_NOTE",
            "CANDIDATES",
            "REVEAL",
          ].includes(type)
            ? { cellIndex: cell }
            : {}),
          ...(value !== undefined ? { value } : {}),
        }),
      );
      if (heartbeat) {
        if (attempt.value?.attemptId === snapshot.attemptId) {
          current.progress.elapsedMillis = snapshot.progress.elapsedMillis;
          current.progress.timingSequence = snapshot.progress.timingSequence;
          timingSequence = Math.max(
            timingSequence,
            snapshot.progress.timingSequence,
          );
        }
      } else {
        adopt(snapshot, true);
        statusMessage.value =
          snapshot.status === "COMPLETED"
            ? t("store.completed")
            : type === "TAKEOVER"
              ? t("store.tookControl")
              : type === "PAUSE"
                ? t("store.paused")
                : type === "RESUME"
                  ? t("store.resumed")
                  : t("store.moveSaved");
      }
    } catch (error) {
      report(error);
      if (error instanceof HttpError && error.status === 409) {
        try {
          adopt(await loadAttempt(current.attemptId), true);
          statusMessage.value = ownsEditor.value
            ? t("store.refreshed")
            : t("store.otherTab");
        } catch (refreshError) {
          report(refreshError);
        }
      }
    } finally {
      pending.value = false;
      saving.value = false;
      if (pauseRequested.value) {
        if (
          type !== "PAUSE" &&
          connected.value &&
          !outcomeUnknown.value &&
          attempt.value &&
          ["READY", "PLAYING"].includes(attempt.value.status)
        ) {
          void command("PAUSE");
        } else if (connected.value && !outcomeUnknown.value)
          pauseRequested.value = false;
      } else if (attempt.value) adopt(attempt.value);
    }
  }

  async function pause() {
    playVisible.value = false;
    stopClock();
    if (
      !attempt.value ||
      !ownsEditor.value ||
      !["READY", "PLAYING"].includes(attempt.value.status)
    )
      return;
    pauseRequested.value = true;
    if (notesWrite) await notesWrite;
    if (!pending.value) await command("PAUSE");
  }
  async function resume() {
    playVisible.value = true;
    pauseRequested.value = false;
    await command("RESUME");
  }
  async function heartbeat() {
    if (
      playVisible.value &&
      editable.value &&
      attempt.value?.status === "PLAYING"
    ) {
      await command("HEARTBEAT");
    } else await refreshAttempt();
  }
  async function resolvePending() {
    if (!uncertain || !connected.value || pending.value) return;
    pending.value = true;
    ++epoch;
    stopClock();
    try {
      const snapshot = await mutate(uncertain.path, uncertain.body);
      sessionStorage.setItem(attemptKey, snapshot.attemptId);
      adopt(snapshot, true);
      pauseRequested.value = snapshot.status === "PLAYING";
      statusMessage.value = t("store.pendingResolved");
    } catch (error) {
      report(error);
      if (error instanceof HttpError && error.status === 409 && attempt.value) {
        try {
          adopt(await loadAttempt(attempt.value.attemptId), true);
          pauseRequested.value = attempt.value?.status === "PLAYING";
        } catch (refreshError) {
          report(refreshError);
        }
      }
    } finally {
      pending.value = false;
      if (pauseRequested.value && connected.value && !outcomeUnknown.value)
        await command("PAUSE");
      else if (attempt.value) adopt(attempt.value);
    }
  }
  async function restart() {
    const current = attempt.value;
    if (!connected.value || pending.value || outcomeUnknown.value || !current)
      return;
    await pause();
    if (!connected.value || pending.value || outcomeUnknown.value) return;
    pending.value = true;
    ++epoch;
    try {
      const snapshot = await mutate(
        "/api/v1/attempts",
        jsonBody(creationSchema, {
          requestId: crypto.randomUUID(),
          restartAttemptId: current.attemptId,
          editorSessionId,
          playerTag: playerTag.value,
        }),
      );
      adopt(snapshot, true);
      sessionStorage.setItem(attemptKey, snapshot.attemptId);
      selectedCell.value = undefined;
      pauseRequested.value = false;
      playVisible.value = true;
      statusMessage.value = t("store.restarted");
    } catch (error) {
      report(error);
    } finally {
      pending.value = false;
    }
  }

  async function saveGame(tag: string): Promise<boolean> {
    if (heartbeatInFlight) await heartbeatInFlight;
    if (
      !bootstrap.value ||
      !attempt.value ||
      pending.value ||
      outcomeUnknown.value ||
      !ownsEditor.value
    )
      return false;
    if (
      !(await persistWheelNotes(
        attempt.value.attemptId,
        wheelNotes.value,
        attempt.value.values.length,
      ))
    )
      return false;
    if (attempt.value.status === "PLAYING") await command("HEARTBEAT");
    if (
      !bootstrap.value ||
      !attempt.value ||
      pending.value ||
      !connected.value ||
      outcomeUnknown.value
    )
      return false;
    if (notesWrite && !(await notesWrite)) return false;
    pending.value = true;
    stopClock();
    try {
      await request(
        bootstrap.value,
        `/api/v1/saves/attempts/${attempt.value.attemptId}`,
        savedGamesSchema,
        {
          method: "POST",
          body: JSON.stringify({
            editorSessionId,
            expectedRevision: attempt.value.revision,
            playerTag: tag,
          }),
        },
      );
      playerTag.value = tag;
      attempt.value.playerTag = tag;
      statusMessage.value = t("store.manualSaved");
      return true;
    } catch (error) {
      report(error);
      return false;
    } finally {
      pending.value = false;
      if (attempt.value) adopt(attempt.value);
    }
  }

  async function loadGame(
    source:
      | { id: string }
      | { attemptId: string }
      | { shareCode: string; playerTag: string },
  ): Promise<boolean> {
    if (
      !bootstrap.value ||
      !connected.value ||
      pending.value ||
      outcomeUnknown.value
    )
      return false;
    if ((notesWrite && !(await notesWrite)) || notesFailed) return false;
    pending.value = true;
    errorMessage.value = "";
    ++epoch;
    try {
      const snapshot = await mutate(
        "id" in source
          ? `/api/v1/saves/${source.id}/load`
          : "attemptId" in source
            ? `/api/v1/saves/unfinished/${source.attemptId}/load`
            : "/api/v1/attempts",
        "shareCode" in source
          ? jsonBody(creationSchema, {
              requestId: crypto.randomUUID(),
              editorSessionId,
              shareCode: source.shareCode,
              playerTag: source.playerTag,
            })
          : jsonBody(saveLoadSchema, {
              requestId: crypto.randomUUID(),
              editorSessionId,
            }),
      );
      sessionStorage.setItem(attemptKey, snapshot.attemptId);
      selectedCell.value = undefined;
      pauseRequested.value = false;
      adopt(snapshot, true);
      statusMessage.value = t("store.loaded");
      return true;
    } catch (error) {
      report(error);
      return false;
    } finally {
      pending.value = false;
    }
  }

  function forgetCurrent(id: string | null) {
    if (!id || attempt.value?.attemptId !== id) return;
    ++epoch;
    stopClock();
    sessionStorage.removeItem(attemptKey);
    attempt.value = undefined;
    selectedCell.value = undefined;
    statusMessage.value = t("store.currentRemoved");
  }

  return {
    attempt,
    wheelNotes,
    stepWheelNote,
    clearWheelNote,
    clearWheelNotes,
    job,
    selectedCell,
    selectedValue,
    preset,
    maxRegionSize,
    difficulty,
    shape,
    playerTag,
    statusMessage,
    errorMessage,
    connected,
    connecting,
    pending,
    saving,
    cancelling,
    ownsEditor,
    maxEntry,
    editable,
    noteMode,
    playVisible,
    elapsedMillis,
    outcomeUnknown,
    pauseRequested,
    tick,
    heartbeat,
    pause,
    resume,
    command,
    restart,
    resolvePending,
    connect,
    refreshAttempt,
    startPuzzle,
    cancelGeneration,
    saveGame,
    loadSavedGame: (id: string) => loadGame({ id }),
    loadUnfinishedGame: (attemptId: string) => loadGame({ attemptId }),
    loadFromCode: (shareCode: string, playerTag: string) =>
      loadGame({ shareCode, playerTag }),
    forgetCurrent,
    enterValue: (value: number) =>
      command(
        noteMode.value && value !== 0 ? "TOGGLE_NOTE" : "SET_VALUE",
        value,
      ),
    cycleValue: (direction: 1 | -1) => command("CYCLE_VALUE", direction),
    takeControl: () => command("TAKEOVER"),
  };
});
