<script setup lang="ts">
import { useRouter } from "vue-router";
import { computed, ref, watch } from "vue";
import { useGameStore } from "../stores/game";
import { useDataStore } from "../stores/data";
import { difficulties, tileShapes, savedGamesSchema } from "../api";
import { contactRuleDescription, shapeLabel } from "../shapes";
import { useI18n } from "vue-i18n";
import { difficultyLabel, presetSizes, boardSizeLabel } from "../i18n";
import PlayerPicker from "../components/PlayerPicker.vue";
import PuzzleShare from "../components/PuzzleShare.vue";
import { dataRequest, loadPlayers, settingsSchema } from "../dataApi";
const game = useGameStore();
const { t, locale } = useI18n();
const router = useRouter();
const data = useDataStore();
const players = ref<string[]>([]);
const saves = ref<ReturnType<typeof savedGamesSchema.parse>>([]);
const savesOpen = ref(false);
const savesBusy = ref(false);
const savesError = ref("");
const shareCode = ref("");
async function openCode() {
  if (await game.loadFromCode(shareCode.value.trim(), setupPlayer.value))
    await router.push("/play");
}
const setupPlayer = ref(
  game.attempt?.playerTag ?? data.settings?.playerTag ?? game.playerTag,
);
watch(
  () => data.settings,
  (settings, previous) => {
    if (settings && !previous)
      setupPlayer.value = game.attempt?.playerTag ?? settings.playerTag;
  },
);
watch(
  () => game.connected,
  async (connected) => {
    if (!connected) return;
    try {
      const saved = await dataRequest("/api/v1/saves", savedGamesSchema);
      players.value = await loadPlayers([
        data.settings?.playerTag ?? "",
        game.playerTag,
        ...saved.map((save) => save.playerTag ?? ""),
      ]);
    } catch (error) {
      savesError.value =
        error instanceof Error
          ? error.message
          : t("setupView.loadPlayersFailed");
    }
  },
  { immediate: true },
);
async function showSaves() {
  savesOpen.value = true;
  savesBusy.value = true;
  savesError.value = "";
  try {
    saves.value = await dataRequest("/api/v1/saves", savedGamesSchema);
  } catch (error) {
    savesError.value =
      error instanceof Error ? error.message : t("setupView.loadSavesFailed");
  } finally {
    savesBusy.value = false;
  }
}
async function openSave(id: string) {
  if (await game.loadSavedGame(id)) await router.push("/play");
}
async function deleteSave(id: string) {
  if (!window.confirm(t("setupView.confirmDelete"))) return;
  savesBusy.value = true;
  savesError.value = "";
  const removed = saves.value.find((save) => save.id === id);
  try {
    saves.value = await dataRequest(`/api/v1/saves/${id}`, savedGamesSchema, {
      method: "DELETE",
    });
    if (removed?.current) game.forgetCurrent(removed.attemptId);
  } catch (error) {
    savesError.value =
      error instanceof Error ? error.message : t("setupView.deleteSaveFailed");
  } finally {
    savesBusy.value = false;
  }
}
// Saved defaults arrive after connecting; editing earlier would be silently overwritten.
const choicesLocked = computed(
  () => game.pending || (game.connected && !data.settings && !data.error),
);
const generationBudgetSeconds = computed(() => {
  const [columns, rows] = game.preset.split("x").map(Number);
  return columns * rows > 45 ? 120 : 45;
});
async function generate() {
  if (await game.startPuzzle(setupPlayer.value)) await router.push("/play");
}
// The last choices made here become the defaults the next time the page opens.
watch(
  () => [game.preset, game.maxRegionSize, game.difficulty, game.shape] as const,
  ([preset, maxRegionSize, difficulty, shape]) => {
    if (choicesLocked.value || !data.settings) return;
    const parsed = settingsSchema
      .pick({
        preset: true,
        maxRegionSize: true,
        difficulty: true,
        shape: true,
      })
      .safeParse({ preset, maxRegionSize, difficulty, shape });
    if (parsed.success) void data.remember(parsed.data);
  },
);
function pickPlayer(player: string) {
  setupPlayer.value = player;
  if (data.settings && /^[A-Za-z]{0,3}$/.test(player))
    void data.remember({ playerTag: player.toUpperCase() });
}
</script>

<template>
  <section class="setup-page" aria-labelledby="setup-title">
    <header class="setup-heading">
      <div>
        <h2 id="setup-title">{{ t("setup") }}</h2>
        <p>{{ t("setupView.subtitle") }}</p>
      </div>
      <div class="setup-navigation" :aria-label="t('setupView.shortcuts')">
        <RouterLink v-if="game.attempt" to="/play">{{
          t("setupView.returnToSaved")
        }}</RouterLink>
        <button
          :disabled="!game.connected || game.pending"
          :aria-expanded="savesOpen"
          aria-controls="saved-games"
          @click="showSaves"
        >
          {{ t("setupView.loadGame") }}
        </button>
      </div>
    </header>
    <section
      v-if="savesOpen"
      id="saved-games"
      class="saved-games"
      aria-labelledby="saved-games-title"
    >
      <div class="saved-games-heading">
        <h3 id="saved-games-title">{{ t("setupView.savedGames") }}</h3>
        <button @click="savesOpen = false">{{ t("common.close") }}</button>
      </div>
      <form class="data-form" @submit.prevent="openCode">
        <label>
          {{ t("sharing.fromCode") }}
          <textarea
            v-model="shareCode"
            rows="3"
            maxlength="8192"
            :disabled="game.pending"
          />
        </label>
        <p>{{ t("sharing.newGame") }}</p>
        <button
          :disabled="
            !shareCode.trim() ||
            game.pending ||
            !game.connected ||
            game.outcomeUnknown
          "
        >
          {{ t("sharing.load") }}
        </button>
      </form>
      <p v-if="savesError" class="error" role="alert">{{ savesError }}</p>
      <p v-if="savesBusy" role="status">{{ t("setupView.loadingSaves") }}</p>
      <p v-else-if="!saves.length && !savesError">
        {{ t("setupView.noSaves") }}
      </p>
      <ul>
        <li v-for="save in saves" :key="save.id">
          <div>
            <strong>{{
              save.current
                ? t("setupView.currentAutomatic")
                : t("setupView.manualSave")
            }}</strong>
            <p>
              {{ save.playerTag || t("common.na") }} ·
              {{ new Date(save.savedAt).toLocaleString(locale) }} ·
              {{ save.columns }} × {{ save.rows
              }}<template v-if="save.difficulty">
                · {{ difficultyLabel(save.difficulty) }}</template
              >
              · {{ save.assisted ? t("common.assisted") : t("common.pure") }} ·
              {{ t("sharing.initialClues") }} : {{ save.initialClueCount ?? "—"
              }}<template
                v-if="save.filledCells != null && save.editableCells != null"
              >
                ·
                {{
                  t("sharing.progress", {
                    filled: save.filledCells,
                    total: save.editableCells,
                    percent:
                      save.editableCells === 0
                        ? "—"
                        : Math.floor(
                            (save.filledCells * 100) / save.editableCells,
                          ),
                  })
                }}</template
              >
            </p>
            <PuzzleShare v-if="save.shareCode" :code="save.shareCode" />
          </div>
          <div class="save-actions">
            <button
              :disabled="savesBusy || game.pending"
              @click="openSave(save.id)"
            >
              {{ t("common.load") }}
            </button>
            <button
              :disabled="savesBusy || game.pending"
              @click="deleteSave(save.id)"
            >
              {{ t("common.delete") }}
            </button>
          </div>
        </li>
      </ul>
    </section>
    <div class="setup-layout">
      <div class="setup-choices">
        <h3>{{ t("setupView.mapSettings") }}</h3>
        <div class="player-field">
          <span class="field-label">{{ t("setupView.playerField") }}</span>
          <PlayerPicker
            :current="setupPlayer"
            :players="players"
            :disabled="choicesLocked"
            :label="t('setupView.playerForNew')"
            @pick="pickPlayer"
          />
        </div>
        <div class="board-field">
          <div class="board-heading">
            <label for="board-preset">{{ t("setupView.boardField") }}</label>
            <details class="generation-info">
              <summary
                :aria-label="t('setupView.howGeneration')"
                :title="t('setupView.howGeneration')"
              >
                i
              </summary>
              <div class="generation-explanation">
                <strong>{{ t("setupView.howMapMade") }}</strong>
                <ol>
                  <li>{{ t("setupView.explain1") }}</li>
                  <li>{{ t("setupView.explain2") }}</li>
                  <li>{{ t("setupView.explain3") }}</li>
                  <li>{{ t("setupView.explain4") }}</li>
                  <li>{{ t("setupView.explain5") }}</li>
                  <li>{{ t("setupView.explain6") }}</li>
                </ol>
              </div>
            </details>
          </div>
          <div class="board-choice">
            <select
              id="board-preset"
              v-model="game.preset"
              :disabled="choicesLocked"
            >
              <option v-for="size in presetSizes" :key="size" :value="size">
                {{ boardSizeLabel(size) }}
              </option>
            </select>
          </div>
        </div>
        <label class="tile-field"
          ><span>{{ t("setupView.tilesField") }}</span
          ><select v-model="game.shape" :disabled="choicesLocked">
            <option v-for="shape in tileShapes" :key="shape" :value="shape">
              {{ shapeLabel(shape) }}
            </option>
          </select></label
        >
        <p class="contact-rule">{{ contactRuleDescription(game.shape) }}</p>
        <label
          ><span>{{ t("setupView.maxRegionField") }}</span
          ><select
            v-model.number="game.maxRegionSize"
            :disabled="choicesLocked"
          >
            <option v-for="size in [5, 6, 7, 8, 9]" :key="size" :value="size">
              {{ t("common.cells", { count: size }) }}
            </option>
          </select></label
        >
        <label
          ><span>{{ t("setupView.difficultyField") }}</span
          ><select v-model="game.difficulty" :disabled="choicesLocked">
            <option
              v-for="difficulty in difficulties"
              :key="difficulty"
              :value="difficulty"
            >
              {{ difficultyLabel(difficulty) }}
            </option>
          </select></label
        >
      </div>
      <aside class="difficulty-guide" aria-labelledby="difficulty-guide-title">
        <h3 id="difficulty-guide-title">
          {{ t("setupView.aboutDifficulty") }}
        </h3>
        <p v-if="game.difficulty === 'EASY'">
          {{ t("setupView.guideEasy") }}
        </p>
        <p v-else-if="game.difficulty === 'MEDIUM'">
          {{ t("setupView.guideMedium") }}
        </p>
        <p v-else-if="game.difficulty === 'HARD'">
          {{ t("setupView.guideHard") }}
        </p>
        <p v-else-if="game.difficulty === 'EXTREME'">
          {{ t("setupView.guideExtreme") }}
        </p>
        <p v-else-if="game.difficulty === 'GODLIKE'">
          {{ t("setupView.guideGodlike") }}
        </p>
        <p v-if="['EASY', 'MEDIUM', 'HARD'].includes(game.difficulty)">
          {{ t("setupView.guideTargets") }}
        </p>
        <p
          v-if="game.difficulty === 'EXTREME' || game.difficulty === 'GODLIKE'"
        >
          {{ t("setupView.guideMinimal") }}
        </p>
      </aside>
    </div>
    <div class="generation-actions">
      <button
        class="primary-button"
        :disabled="!game.connected || game.pending"
        @click="generate"
      >
        {{
          game.pending
            ? t("setupView.working", {
                tryNumber: game.job?.tryNumber ?? 1,
                elapsed: Math.floor((game.job?.elapsedMillis ?? 0) / 1000),
                budget: generationBudgetSeconds,
              })
            : t("setupView.generate")
        }}
      </button>
      <button
        v-if="game.job"
        class="text-button"
        :disabled="game.cancelling || !game.connected"
        @click="game.cancelGeneration"
      >
        {{
          game.cancelling
            ? t("setupView.cancelling")
            : t("setupView.cancelGeneration")
        }}
      </button>
      <p>{{ t("setupView.uniqueGuarantee") }}</p>
    </div>
  </section>
</template>

<style scoped>
.setup-page {
  max-width: none;
  padding: clamp(20px, 3vw, 36px);
  border-color: var(--line-color);
  border-radius: 12px;
}
.setup-heading,
.setup-navigation,
.saved-games-heading,
.saved-games li,
.save-actions {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
.setup-heading {
  padding-bottom: 24px;
  border-bottom: 1px solid var(--line-color);
}
.setup-heading h2,
.saved-games h3 {
  margin: 0;
}
.setup-heading p,
.generation-actions p,
.saved-games li p {
  margin: 8px 0 0;
  color: var(--muted-color);
  line-height: 1.5;
}
.setup-navigation a {
  display: inline-flex;
  align-items: center;
  min-height: 44px;
  padding: 8px 14px;
  border: 1px solid var(--line-color);
  border-radius: 3px;
  text-decoration: none;
}
.setup-layout {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
  gap: clamp(24px, 4vw, 56px);
  padding: 24px 0;
}
.setup-layout h3 {
  margin: 0 0 20px;
}
.setup-choices {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  column-gap: 20px;
  min-width: 0;
  align-content: start;
}
.setup-choices > h3,
.tile-field,
.contact-rule {
  grid-column: 1 / -1;
}
.setup-choices label,
.player-field,
.board-field {
  margin-bottom: 18px;
}
.board-heading {
  min-height: 21px;
  margin-bottom: 7px;
  font-size: 12px;
}
.contact-rule {
  margin-top: 0;
}
.field-label {
  display: block;
  margin-bottom: 7px;
  font-family: Consolas, monospace;
  font-size: 12px;
  letter-spacing: 0.08em;
  color: var(--muted-color);
}
.setup-choices label span {
  font-size: 12px;
}
.setup-choices :deep(select) {
  min-height: 44px;
  font-size: 14px;
}
.player-field :deep(.player-picker) {
  display: flex;
}
.player-field :deep(select) {
  flex: 1;
}
.setup-choices p,
.difficulty-guide p {
  color: var(--muted-color);
  line-height: 1.6;
}
.difficulty-guide {
  padding: 24px;
  border: 1px solid var(--line-color);
  border-radius: 8px;
  align-self: start;
  background: color-mix(
    in srgb,
    var(--page-background) 65%,
    var(--panel-background)
  );
}
.generation-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 16px;
  padding-top: 24px;
  border-top: 1px solid var(--line-color);
}
.generation-actions .primary-button {
  width: auto;
  min-width: min(100%, 260px);
  min-height: 52px;
  justify-content: center;
  margin: 0;
  padding: 14px 24px;
  border: 2px solid var(--accent-color);
  border-radius: 6px;
  background: var(--accent-color);
  color: var(--page-background);
  font-size: 14px;
  font-weight: 700;
}
.generation-actions .primary-button:hover:not(:disabled) {
  background: color-mix(in srgb, var(--accent-color) 85%, var(--text-color));
}
.generation-actions p,
.generation-actions .text-button {
  margin: 0;
}
.saved-games {
  margin-top: 24px;
  padding: 20px;
  border: 1px solid var(--line-color);
  border-radius: 8px;
}
.saved-games ul {
  list-style: none;
  padding: 0;
  margin-bottom: 0;
}
.saved-games li {
  padding: 16px 0;
  border-top: 1px solid var(--line-color);
}
.saved-games li p {
  overflow-wrap: anywhere;
}
@media (max-width: 760px) {
  .setup-layout,
  .setup-choices {
    grid-template-columns: minmax(0, 1fr);
  }
  .generation-actions .primary-button {
    width: 100%;
  }
}
.board-heading {
  display: flex;
  align-items: baseline;
  gap: 8px;
}
.board-heading > label {
  margin-bottom: 0;
}
.generation-info {
  position: relative;
}
.generation-info > summary {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 18px;
  height: 18px;
  border: 1px solid currentColor;
  border-radius: 50%;
  font-size: 12px;
  cursor: pointer;
  list-style: none;
}
.generation-info > summary::-webkit-details-marker {
  display: none;
}
.generation-explanation {
  position: absolute;
  z-index: 5;
  top: 26px;
  left: 0;
  width: min(460px, calc(100vw - 100px));
  max-height: 60vh;
  overflow: auto;
  padding: 18px;
  border: 1px solid var(--line-color);
  border-radius: 8px;
  background: var(--panel-background);
  box-shadow: 0 8px 24px #0004;
  font-size: 14px;
  line-height: 1.5;
}
.generation-explanation ol {
  margin-bottom: 0;
  padding-left: 20px;
}
.generation-explanation li + li {
  margin-top: 10px;
}
</style>
