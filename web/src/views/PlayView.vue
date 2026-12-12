<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from "vue";
import { onBeforeRouteLeave, useRouter } from "vue-router";
import { useI18n } from "vue-i18n";
import { useGameStore } from "../stores/game";
import { useDataStore } from "../stores/data";
import TerrainBoard from "../components/TerrainBoard.vue";
import PlayerPicker from "../components/PlayerPicker.vue";
import { biomes } from "../terrain";
import { contactRuleDescription, shapeLabel } from "../shapes";
import { boardSizeLabel, difficultyLabel } from "../i18n";
import { assignPlayer, loadPlayers } from "../dataApi";
import type { CommandType } from "../api";
const game = useGameStore();
const data = useDataStore();
const router = useRouter();
const terrainBoard = ref<InstanceType<typeof TerrainBoard>>();
const selectedRegion = computed(
  () => game.attempt?.regionIds[game.selectedCell ?? -1],
);
const selectedBiome = computed(() => {
  if (!terrainBoard.value) return undefined;
  const biome = terrainBoard.value.selectedBiome;
  return biome === undefined ? undefined : biomes[biome];
});
const help = ref<HTMLDialogElement>();
const { t, locale } = useI18n();
const time = computed(() => {
  const seconds = Math.floor(game.elapsedMillis / 1_000);
  return `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, "0")}`;
});
const currentDate = ref(new Date());
const currentTime = computed(() =>
  currentDate.value.toLocaleTimeString(locale.value, {
    hour: "2-digit",
    minute: "2-digit",
    hour12: false,
  }),
);
let wallClockTimer: number | undefined;
const clueCount = computed(
  () => game.attempt?.givens.filter((value) => value !== 0).length ?? 0,
);
const canHint = computed(() =>
  game.attempt?.values.some(
    (value, cell) =>
      value === 0 &&
      game.attempt?.givens[cell] === 0 &&
      game.attempt.progress.notes[cell] === 0 &&
      !game.wheelNotes[cell],
  ),
);
const boardName = computed(() => {
  const current = game.attempt;
  if (!current) return "";
  const size = boardSizeLabel(`${current.columns}x${current.rows}`);
  const tiles = shapeLabel(current.puzzleSettings?.shape ?? "SQUARE");
  return `${size.replace(/^(\d+)x(\d+)$/, "$1 × $2")} · ${tiles}`;
});
const win = ref<HTMLDialogElement>();
const winPlayer = ref("");
const winPlayers = ref<string[]>([]);
const winMessage = ref("");
const winBusy = ref(false);
const saveDialog = ref<HTMLDialogElement>();
const savePlayer = ref("");
const savePlayers = ref<string[]>([]);
const saveError = ref("");
async function openSaveDialog() {
  savePlayer.value = game.playerTag;
  saveError.value = "";
  saveDialog.value?.showModal();
  try {
    savePlayers.value = await loadPlayers([savePlayer.value]);
  } catch (error) {
    saveError.value =
      error instanceof Error ? error.message : t("setupView.loadPlayersFailed");
  }
}
async function saveGame() {
  if (await game.saveGame(savePlayer.value)) saveDialog.value?.close();
  else saveError.value = game.errorMessage || t("playView.saveFailed");
}
watch(
  () => [game.attempt?.attemptId, game.attempt?.status] as const,
  async ([id, status], previous) => {
    if (
      status !== "COMPLETED" ||
      !previous ||
      previous[0] !== id ||
      previous[1] === "COMPLETED"
    )
      return;
    winPlayer.value = game.attempt?.playerTag ?? data.settings?.playerTag ?? "";
    winMessage.value = "";
    if (!win.value?.open) win.value?.showModal();
    try {
      winPlayers.value = await loadPlayers([winPlayer.value]);
    } catch {
      winPlayers.value = winPlayer.value ? [winPlayer.value] : [];
    }
  },
);
const shameMessages: Partial<Record<CommandType, string>> = {
  UNDO: "playView.shameTimeTravel",
  REDO: "playView.shameTimeTravel",
  RESTORE_CHECKPOINT: "playView.shameTimeTravel",
  CHECK_SOLUTION: "playView.shameVerify",
  EXPLAIN: "playView.shameExplain",
  HINT: "playView.shameHint",
};
const shame = ref<HTMLDialogElement>();
const shameMessage = ref("");
// When the shaming action also solves the puzzle, the notice joins the victory popup instead of stacking a second dialog.
const winShame = ref<{ attemptId: string; message: string }>();
async function assistedCommand(type: CommandType) {
  const before = game.attempt;
  await game.command(type);
  const after = game.attempt;
  if (
    !before ||
    before.progress.assisted ||
    after?.attemptId !== before.attemptId ||
    !after.progress.assisted
  )
    return;
  const key = shameMessages[type];
  const message = key ? t(key) : "";
  if (after.status === "COMPLETED") {
    winShame.value = { attemptId: after.attemptId, message };
    return;
  }
  shameMessage.value = message;
  if (!shame.value?.open) shame.value?.showModal();
}
async function pickWinner(tag: string) {
  const attemptId = game.attempt?.attemptId;
  if (!attemptId || winBusy.value) return;
  winBusy.value = true;
  winMessage.value = "";
  try {
    await assignPlayer(attemptId, tag);
    winPlayer.value = tag;
    if (tag && !winPlayers.value.includes(tag))
      winPlayers.value = [...winPlayers.value, tag].sort();
    if (data.settings && data.settings.playerTag !== tag)
      await data.save({ ...data.settings, playerTag: tag });
    winMessage.value = tag
      ? t("playView.resultSavedFor", { tag })
      : t("playView.playerCleared");
  } catch (reason) {
    winMessage.value =
      reason instanceof Error ? reason.message : t("playView.savePlayerFailed");
  } finally {
    winBusy.value = false;
  }
}
function newPuzzle() {
  win.value?.close();
  void router.push("/setup");
}
const boardDisabled = computed(() => !game.editable);
const slowSave = ref(false);
let slowSaveTimer: number | undefined;
watch(
  () => game.saving,
  (saving) => {
    window.clearTimeout(slowSaveTimer);
    if (saving)
      slowSaveTimer = window.setTimeout(() => (slowSave.value = true), 400);
    else slowSave.value = false;
  },
);

function select(index: number, event: MouseEvent) {
  game.selectedCell = index;
  if (game.cycleMode && event.detail > 0) {
    game.clearWheelNote(index);
    void game.cycleValue(1);
  }
}
function secondary(index: number) {
  game.selectedCell = index;
  if (game.cycleMode) {
    game.clearWheelNote(index);
    void game.cycleValue(-1);
  }
}
const confetti = Array.from({ length: 36 }, (_, index) => ({
  left: `${(index * 37) % 100}%`,
  delay: `${(index % 9) * 0.12}s`,
  duration: `${2.2 + (index % 5) * 0.35}s`,
  color: ["#f4c8bd", "#efe0a5", "#bfe0ce", "#c4deec", "#e0cbe5", "#ffb703"][
    index % 6
  ],
  turn: `${index % 2 ? "" : "-"}${360 + (index % 4) * 180}deg`,
}));
async function onKeydown(event: KeyboardEvent) {
  if (event.target instanceof HTMLElement && event.target.closest("dialog"))
    return;
  if (
    event.target instanceof HTMLElement &&
    (event.target.matches("input,select,textarea") ||
      event.target.isContentEditable)
  )
    return;
  if (event.repeat || event.altKey) return;
  if (event.ctrlKey || event.metaKey) {
    if (event.key.toLowerCase() === "z") {
      event.preventDefault();
      const type = event.shiftKey ? "REDO" : "UNDO";
      const available = event.shiftKey
        ? game.attempt?.progress.canRedo
        : game.attempt?.progress.canUndo;
      if (game.editable && available) void assistedCommand(type);
    }
    return;
  }
  if (/^[1-9]$/.test(event.key)) {
    event.preventDefault();
    game.clearWheelNote(game.selectedCell);
    void game.enterValue(Number(event.key));
  } else if (["Backspace", "Delete", "0"].includes(event.key)) {
    event.preventDefault();
    game.clearWheelNote(game.selectedCell);
    void game.command("SET_VALUE", 0);
  } else if (
    (event.key.startsWith("Arrow") || ["Home", "End"].includes(event.key)) &&
    game.attempt
  ) {
    event.preventDefault();
    const current = game.selectedCell ?? 0;
    const columns = game.attempt.columns;
    const delta =
      event.key === "Home"
        ? -(current % columns)
        : event.key === "End"
          ? columns - 1 - (current % columns)
          : {
              ArrowLeft: -1,
              ArrowRight: 1,
              ArrowUp: -columns,
              ArrowDown: columns,
            }[event.key];
    if (delta === undefined) return;
    const next = current + delta;
    if (
      next < 0 ||
      next >= game.attempt.values.length ||
      (Math.abs(delta) === 1 &&
        Math.floor(next / columns) !== Math.floor(current / columns))
    )
      return;
    game.selectedCell = next;
    await terrainBoard.value?.focus(next);
  }
}
function checkpoint() {
  if (
    !game.attempt?.progress.hasCheckpoint ||
    window.confirm(t("playView.confirmCheckpoint"))
  ) {
    void game.command("CHECKPOINT");
  }
}
function restore() {
  if (window.confirm(t("playView.confirmRestore"))) {
    void assistedCommand("RESTORE_CHECKPOINT");
  }
}
function restart() {
  if (window.confirm(t("playView.confirmRestart"))) void game.restart();
}
function visibility() {
  if (!document.hidden) {
    currentDate.value = new Date();
    void game.heartbeat();
  }
}
function pageHide() {
  void game.pause();
}
onMounted(() => {
  game.playVisible = true;
  wallClockTimer = window.setInterval(() => {
    currentDate.value = new Date();
  }, 1_000);
  document.addEventListener("visibilitychange", visibility);
  window.addEventListener("pagehide", pageHide);
});
onBeforeRouteLeave(async () => {
  await game.pause();
});
onUnmounted(() => {
  window.clearInterval(wallClockTimer);
  window.clearTimeout(slowSaveTimer);
  void game.pause();
  document.removeEventListener("visibilitychange", visibility);
  window.removeEventListener("pagehide", pageHide);
});
</script>

<template>
  <section
    class="board-area"
    :aria-label="t('playView.boardLabel')"
    @keydown="onKeydown"
  >
    <template v-if="game.attempt">
      <div class="board-meta">
        <span
          >{{ boardName }} ·
          {{ t(`status.${game.attempt.status}`) }}
          {{
            game.attempt.progress.replay ? ` · ${t("status.replay")}` : ""
          }}</span
        >
        <span
          class="save-indicator"
          :class="{ visible: slowSave }"
          role="status"
          :aria-hidden="!slowSave"
          >{{ t("playView.savingToJava") }}</span
        >
        <span>{{
          t("playView.revision", {
            revision: game.attempt.revision,
            moves: game.attempt.moveCount,
          })
        }}</span>
      </div>
      <div class="play-toolbar">
        <RouterLink to="/setup">{{ t("setup") }}</RouterLink>
        <button
          :disabled="
            !game.connected ||
            !game.ownsEditor ||
            game.pending ||
            game.outcomeUnknown ||
            game.attempt.status === 'COMPLETED'
          "
          @click="openSaveDialog"
        >
          {{ t("playView.saveGame") }}
        </button>
        <button
          :disabled="!game.connected || game.outcomeUnknown"
          @click="restart"
        >
          {{ t("playView.restart") }}
        </button>
        <button
          v-if="game.connected && !game.ownsEditor"
          @click="game.takeControl"
        >
          {{ t("playView.takeControl") }}
        </button>
      </div>
      <dialog ref="saveDialog" aria-labelledby="save-title">
        <h2 id="save-title">{{ t("playView.saveGame") }}</h2>
        <p>{{ t("playView.saveDescription") }}</p>
        <PlayerPicker
          :current="savePlayer"
          :players="savePlayers"
          :disabled="game.pending"
          :label="t('playView.playerForSave')"
          @pick="savePlayer = $event"
        />
        <p v-if="saveError" class="error" role="alert">{{ saveError }}</p>
        <button :disabled="game.pending" @click="saveGame">
          {{ t("common.save") }}
        </button>
        <button :disabled="game.pending" @click="saveDialog?.close()">
          {{ t("common.cancel") }}
        </button>
      </dialog>
      <p v-if="game.attempt.status === 'SUSPENDED'">
        {{ t("playView.pausedNotice") }}
      </p>
      <div class="play-layout">
        <TerrainBoard
          ref="terrainBoard"
          :attempt="game.attempt"
          :selected="game.selectedCell"
          :disabled="
            !game.connected ||
            game.attempt.status === 'SUSPENDED' ||
            game.attempt.status === 'COMPLETED'
          "
          :reduced-detail="data.settings?.reducedDetail ?? false"
          :wheel-notes="game.wheelNotes"
          @select="select"
          @secondary="secondary"
          @focus-cell="game.selectedCell = $event"
          @note="game.stepWheelNote"
        >
          <template #actions>
            <button
              :disabled="boardDisabled || !game.attempt.progress.canUndo"
              :title="t('playView.undoTitle')"
              @click="assistedCommand('UNDO')"
            >
              {{ t("playView.undo") }}
            </button>
            <button
              :disabled="boardDisabled || !game.attempt.progress.canRedo"
              title="Ctrl+Shift+Z"
              @click="assistedCommand('REDO')"
            >
              {{ t("playView.redo") }}
            </button>
            <button
              :disabled="boardDisabled"
              :title="t('playView.verifyTitle')"
              @click="assistedCommand('CHECK_SOLUTION')"
            >
              {{ t("playView.verify") }}
            </button>
            <button
              :disabled="boardDisabled"
              :title="t('playView.obviousHintTitle')"
              @click="assistedCommand('EXPLAIN')"
            >
              {{ t("playView.obviousHint") }}
            </button>
            <button
              :disabled="boardDisabled || !canHint"
              :title="t('playView.randomHintTitle')"
              @click="assistedCommand('HINT')"
            >
              {{ t("playView.randomHint") }}
            </button>
            <button
              v-if="game.attempt.status === 'SUSPENDED'"
              :disabled="
                !game.connected || !game.ownsEditor || game.outcomeUnknown
              "
              @click="game.resume"
            >
              {{ t("playView.resume") }}
            </button>
            <button
              v-else-if="game.attempt.status !== 'COMPLETED'"
              :disabled="boardDisabled"
              @click="game.pause"
            >
              {{ t("playView.pause") }}
            </button>
            <button
              :disabled="!Object.keys(game.wheelNotes).length"
              @click="game.clearWheelNotes"
            >
              {{ t("playView.clearNotes") }}
            </button>
          </template>
          <template #feedback="{ fullscreen }">
            <p v-if="game.attempt.progress.helpMessage" role="status">
              {{ game.attempt.progress.helpMessage }}
            </p>
            <p
              v-if="fullscreen && game.errorMessage"
              class="error"
              role="alert"
            >
              {{ game.errorMessage }}
            </p>
          </template>
          <template #hud>
            <dl class="hud" :aria-label="t('playView.gameInformation')">
              <div>
                <dt>{{ t("playView.clock") }}</dt>
                <dd>
                  <time
                    :aria-label="t('playView.currentLocalTime')"
                    :datetime="currentDate.toISOString()"
                    >{{ currentTime }}</time
                  >
                </dd>
              </div>
              <div>
                <dt>{{ t("playView.time") }}</dt>
                <dd>
                  <time :aria-label="t('playView.activeElapsed')">{{
                    time
                  }}</time>
                </dd>
              </div>
              <div>
                <dt>{{ t("playView.clicks") }}</dt>
                <dd :aria-label="t('playView.totalClicks')">
                  {{ game.attempt.progress.totalClicks }}
                </dd>
              </div>
              <div>
                <dt>{{ t("playView.board") }}</dt>
                <dd>{{ boardName }}</dd>
              </div>
              <div v-if="game.attempt.puzzleSettings">
                <dt>{{ t("playView.difficulty") }}</dt>
                <dd>
                  {{
                    t("playView.difficultySummary", {
                      difficulty: difficultyLabel(
                        game.attempt.puzzleSettings.difficulty,
                      ),
                      max: game.attempt.puzzleSettings.maxRegionSize,
                      clues: clueCount,
                    })
                  }}
                </dd>
              </div>
            </dl>
          </template>
        </TerrainBoard>
        <aside class="play-inspector" :aria-label="t('playView.toolsLabel')">
          <h2>{{ t("playView.fieldNotes") }}</h2>
          <div
            v-if="selectedRegion !== undefined"
            class="selected-region"
            :aria-label="t('playView.selectedRegionDetails')"
          >
            <div class="region-inspector-heading">
              <i
                aria-hidden="true"
                :style="{
                  background: selectedBiome?.color,
                }"
              ></i>
              <div>
                <span>{{
                  t("playView.region", { number: selectedRegion + 1 })
                }}</span>
                <strong>{{
                  selectedBiome ? t(`biome.${selectedBiome.name}`) : ""
                }}</strong>
              </div>
              <b>{{ t("common.cells", { count: game.maxEntry }) }}</b>
            </div>
            <div class="region-cell-meta">
              <span v-if="game.attempt.cellPolygons">{{
                t("playView.tile", { number: (game.selectedCell ?? 0) + 1 })
              }}</span>
              <span v-else>{{
                t("playView.rowColumn", {
                  row:
                    Math.floor(
                      (game.selectedCell ?? 0) / game.attempt.columns,
                    ) + 1,
                  column: ((game.selectedCell ?? 0) % game.attempt.columns) + 1,
                })
              }}</span>
              <span>{{
                game.attempt.progress.hintedCells.includes(
                  game.selectedCell ?? -1,
                )
                  ? t("playView.fixedHint")
                  : game.attempt.givens[game.selectedCell ?? -1]
                    ? t("playView.fixedClue")
                    : t("playView.editableCell")
              }}</span>
            </div>
          </div>
          <p v-else class="selected-region">
            {{ t("playView.selectPrompt") }}
          </p>
          <button @click="help?.showModal()">
            {{ t("playView.rulesHelp") }}
          </button>
          <div class="play-toolbar">
            <label
              ><input v-model="game.cycleMode" type="checkbox" />{{
                t("playView.cycleMode")
              }}</label
            >
          </div>
          <div class="play-toolbar">
            <button :disabled="boardDisabled" @click="checkpoint">
              {{ t("playView.saveCheckpoint") }}
            </button>
            <button
              :disabled="boardDisabled || !game.attempt.progress.hasCheckpoint"
              @click="restore"
            >
              {{ t("playView.restoreCheckpoint") }}
            </button>
          </div>
          <p v-if="game.attempt.status === 'COMPLETED'" class="completion">
            {{
              t("playView.completion", {
                time,
                entries: game.attempt.progress.valueEntryCount,
                wrong: game.attempt.progress.wrongEntryCount,
              })
            }}
          </p>
          <p>
            {{ t("playView.sideHelp") }}
          </p>
        </aside>
      </div>
      <dialog
        ref="win"
        class="win-dialog"
        aria-labelledby="win-title"
        @click.self="win?.close()"
      >
        <div class="win-confetti" aria-hidden="true">
          <i
            v-for="(piece, index) in confetti"
            :key="index"
            :style="{
              left: piece.left,
              background: piece.color,
              animationDelay: piece.delay,
              animationDuration: piece.duration,
              '--turn': piece.turn,
            }"
          ></i>
        </div>
        <div class="win-card">
          <div class="win-trophy" aria-hidden="true">★</div>
          <p class="win-kicker">{{ t("playView.puzzleSolved") }}</p>
          <h2 id="win-title">{{ t("playView.wellPlayed") }}</h2>
          <p>
            {{
              game.attempt.progress.assisted
                ? t("playView.assistedShame")
                : t("playView.pureFame")
            }}
          </p>
          <p
            v-if="winShame?.attemptId === game.attempt.attemptId"
            class="win-busted"
          >
            <strong>{{ t("playView.busted") }}</strong> {{ winShame.message }}
            {{ t("playView.bustedSuffix") }}
          </p>
          <p class="win-board">
            {{ boardName }}
            <template v-if="game.attempt.puzzleSettings">
              ·
              {{
                t("playView.winBoardDetails", {
                  difficulty: difficultyLabel(
                    game.attempt.puzzleSettings.difficulty,
                  ),
                  max: game.attempt.puzzleSettings.maxRegionSize,
                })
              }}
            </template>
          </p>
          <dl class="win-stats">
            <div>
              <dt>{{ t("playView.time") }}</dt>
              <dd>{{ time }}</dd>
            </div>
            <div>
              <dt>{{ t("playView.accuracy") }}</dt>
              <dd>
                {{
                  game.attempt.progress.legacyAccuracy === null
                    ? "—"
                    : `${game.attempt.progress.legacyAccuracy}%`
                }}
              </dd>
            </div>
            <div>
              <dt>{{ t("playView.clicks") }}</dt>
              <dd>{{ game.attempt.progress.totalClicks }}</dd>
            </div>
            <div>
              <dt>{{ t("playView.missed") }}</dt>
              <dd>{{ game.attempt.progress.totalMissClicks }}</dd>
            </div>
          </dl>
          <div class="win-player">
            <span>{{ t("common.player") }}</span>
            <PlayerPicker
              :current="winPlayer"
              :players="winPlayers"
              :disabled="winBusy"
              :label="t('playView.playerForResult')"
              @pick="pickWinner"
            />
          </div>
          <p v-if="winMessage" class="win-message" role="status">
            {{ winMessage }}
          </p>
          <div class="win-actions">
            <button class="primary" @click="newPuzzle">
              {{ t("playView.newPuzzle") }}
            </button>
            <button @click="win?.close()">{{ t("common.close") }}</button>
          </div>
        </div>
      </dialog>
      <dialog
        ref="shame"
        class="win-dialog shame-dialog"
        aria-labelledby="shame-title"
        @click.self="shame?.close()"
      >
        <div class="win-card">
          <div class="win-trophy" aria-hidden="true">👀</div>
          <p class="win-kicker">{{ t("playView.assistedGame") }}</p>
          <h2 id="shame-title">{{ t("playView.busted") }}</h2>
          <p>{{ shameMessage }}</p>
          <p>{{ t("playView.bustedSuffix") }}</p>
          <div class="win-actions">
            <button class="primary" @click="shame?.close()">
              {{ t("playView.noRegrets") }}
            </button>
          </div>
        </div>
      </dialog>
      <dialog ref="help" class="rules-dialog" aria-labelledby="rules-title">
        <h2 id="rules-title">{{ t("playView.rulesTitle") }}</h2>
        <p>
          {{ t("playView.rules1") }}
          {{
            contactRuleDescription(
              game.attempt.puzzleSettings?.shape ?? "SQUARE",
            )
          }}
        </p>
        <p>
          {{ t("playView.rules2") }}
        </p>
        <p>
          {{ t("playView.rules3") }}
        </p>
        <p>
          {{ t("playView.rules4") }}
        </p>
        <p>
          {{ t("playView.rules5") }}
        </p>
        <form method="dialog">
          <button>{{ t("playView.closeHelp") }}</button>
        </form>
      </dialog>
    </template>
    <div v-else class="empty-board">
      <p>{{ t("noGame") }}</p>
      <RouterLink to="/setup">{{ t("setup") }}</RouterLink>
    </div>
  </section>
</template>
