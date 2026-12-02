<script setup lang="ts">
import { useRouter } from "vue-router";
import { computed, ref, watch } from "vue";
import { useGameStore } from "../stores/game";
import { useDataStore } from "../stores/data";
import { difficulties, tileShapes, savedGamesSchema } from "../api";
import { contactRuleDescription, shapeLabels } from "../shapes";
import PlayerPicker from "../components/PlayerPicker.vue";
import { dataRequest, loadPlayers } from "../dataApi";
const game = useGameStore();
const router = useRouter();
const data = useDataStore();
const players = ref<string[]>([]);
const saves = ref<ReturnType<typeof savedGamesSchema.parse>>([]);
const savesOpen = ref(false);
const savesBusy = ref(false);
const savesError = ref("");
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
        error instanceof Error ? error.message : "Could not load players.";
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
      error instanceof Error ? error.message : "Could not load saved games.";
  } finally {
    savesBusy.value = false;
  }
}
async function openSave(id: string) {
  if (await game.loadSavedGame(id)) await router.push("/play");
}
async function deleteSave(id: string) {
  if (!window.confirm("Delete this saved game? This cannot be undone.")) return;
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
      error instanceof Error ? error.message : "Could not delete the save.";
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
</script>

<template>
  <section class="setup-page" aria-labelledby="setup-title">
    <header class="setup-heading">
      <div>
        <h2 id="setup-title">New puzzle</h2>
        <p>Choose your player and map, then start exploring.</p>
      </div>
      <div class="setup-navigation" aria-label="Game shortcuts">
        <RouterLink v-if="game.attempt" to="/play"
          >Return to saved game</RouterLink
        >
        <button
          :disabled="!game.connected || game.pending"
          :aria-expanded="savesOpen"
          aria-controls="saved-games"
          @click="showSaves"
        >
          Load game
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
        <h3 id="saved-games-title">Saved games</h3>
        <button @click="savesOpen = false">Close</button>
      </div>
      <p v-if="savesError" class="error" role="alert">{{ savesError }}</p>
      <p v-if="savesBusy" role="status">Loading saved games...</p>
      <p v-else-if="!saves.length && !savesError">No saved games.</p>
      <ul>
        <li v-for="save in saves" :key="save.id">
          <div>
            <strong>{{
              save.current ? "Current (automatic)" : "Manual save"
            }}</strong>
            <p>
              {{ save.playerTag || "N/A" }} ·
              {{ new Date(save.savedAt).toLocaleString() }} ·
              {{ save.columns }} × {{ save.rows
              }}<template v-if="save.difficulty">
                · {{ save.difficulty }}</template
              >
              · {{ save.assisted ? "Assisted" : "Pure" }}
            </p>
          </div>
          <div class="save-actions">
            <button
              :disabled="savesBusy || game.pending"
              @click="openSave(save.id)"
            >
              Load
            </button>
            <button
              :disabled="savesBusy || game.pending"
              @click="deleteSave(save.id)"
            >
              Delete
            </button>
          </div>
        </li>
      </ul>
    </section>
    <div class="setup-layout">
      <div class="setup-choices">
        <h3>Map settings</h3>
        <div class="player-field">
          <span class="field-label">PLAYER</span>
          <PlayerPicker
            :current="setupPlayer"
            :players="players"
            :disabled="choicesLocked"
            label="Player for new puzzle"
            @pick="setupPlayer = $event"
          />
        </div>
        <div class="board-field">
          <div class="board-heading">
            <label for="board-preset">BOARD</label>
            <details class="generation-info">
              <summary
                aria-label="How puzzle generation works"
                title="How puzzle generation works"
              >
                i
              </summary>
              <div class="generation-explanation">
                <strong>How your map is made</strong>
                <ol>
                  <li>
                    Board size sets the number of tiles: Titan has 240. Squares
                    use the displayed rows and columns; other tile shapes use
                    the same total in a compact arrangement. Bigger maps give
                    you more to solve, not automatically harder individual
                    moves.
                  </li>
                  <li>
                    A random seed is the generator's starting number. It guides
                    its choices, so the same seed and settings can reproduce a
                    map with the same generator version.
                  </li>
                  <li>
                    The generator builds connected regions and a complete, valid
                    number filling. A region of five tiles contains 1 to 5, and
                    equal numbers cannot share an edge. With Sides + corners,
                    they cannot touch at a corner either. Max region is a limit,
                    not a requirement that every region be that size.
                  </li>
                  <li>
                    It repeatedly reshapes neighbouring regions into random
                    connected patches, keeping only changes that still allow a
                    valid filling. The final shapes have no fixed width or
                    height. Not every possible map is equally likely.
                  </li>
                  <li>
                    It hides numbers according to your difficulty, checking that
                    the clues still lead to exactly one solution. Extreme also
                    checks that short, step-by-step reasoning can finish the
                    puzzle.
                  </li>
                  <li>
                    A final check proves there is exactly one solution before
                    you play. If a try cannot finish its checks, a new seed is
                    tried. Maps of up to 45 tiles have a 45-second total budget,
                    with up to 15 seconds per try. Larger maps have a two-minute
                    total budget, with up to 40 seconds per try. If verification
                    cannot finish, generation reports failure instead of giving
                    you an unchecked puzzle.
                  </li>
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
              <option value="3x3">Supermini · 3 × 3</option>
              <option value="4x4">Mini · 4 × 4</option>
              <option value="5x5">Small · 5 × 5</option>
              <option value="7x5">Medium · 7 × 5</option>
              <option value="9x5">Big · 9 × 5</option>
              <option value="15x10">Uber · 15 × 10</option>
              <option value="20x12">Titan · 20 × 12</option>
            </select>
          </div>
        </div>
        <label class="tile-field"
          ><span>TILES</span
          ><select v-model="game.shape" :disabled="choicesLocked">
            <option v-for="shape in tileShapes" :key="shape" :value="shape">
              {{ shapeLabels[shape] }}
            </option>
          </select></label
        >
        <p class="contact-rule">{{ contactRuleDescription(game.shape) }}</p>
        <label
          ><span>MAX REGION</span
          ><select
            v-model.number="game.maxRegionSize"
            :disabled="choicesLocked"
          >
            <option v-for="size in [5, 6, 7, 8, 9]" :key="size" :value="size">
              {{ size }} cells
            </option>
          </select></label
        >
        <label
          ><span>DIFFICULTY</span
          ><select v-model="game.difficulty" :disabled="choicesLocked">
            <option
              v-for="difficulty in difficulties"
              :key="difficulty"
              :value="difficulty"
            >
              {{ difficulty.charAt(0) + difficulty.slice(1).toLowerCase() }}
            </option>
          </select></label
        >
      </div>
      <aside class="difficulty-guide" aria-labelledby="difficulty-guide-title">
        <h3 id="difficulty-guide-title">About this difficulty</h3>
        <p v-if="game.difficulty === 'EASY'">
          More starting numbers to help you get going: the generator aims to
          leave about 35% of the tiles filled. Every puzzle has exactly one
          solution.
        </p>
        <p v-else-if="game.difficulty === 'MEDIUM'">
          A little less guidance: about 30% of the tiles start filled, leaving
          more connections for you to work out. Every puzzle has exactly one
          solution.
        </p>
        <p v-else-if="game.difficulty === 'HARD'">
          Fewer starting numbers: about 24% of the tiles start filled. You may
          need to test possibilities and follow their consequences. Every puzzle
          has exactly one solution.
        </p>
        <p v-else-if="game.difficulty === 'EXTREME'">
          As few clues as we can keep while checking a step-by-step way to solve
          it. Sometimes you must reason, "If this tile were 3, something would
          become impossible, so it cannot be 3." Each such check uses at most 10
          forced placements, without making another guess inside it. Exactly one
          solution is guaranteed.
        </p>
        <p v-else-if="game.difficulty === 'GODLIKE'">
          Clues are removed until removing any one more would allow several
          solutions. There is still exactly one answer, but finding it may mean
          following a long "what if?" chain, including testing another
          possibility inside your first one. Unlike Extreme, there is no
          short-reasoning guarantee.
        </p>
        <p v-if="['EASY', 'MEDIUM', 'HARD'].includes(game.difficulty)">
          These percentages are targets: extra clues stay if removing them would
          allow several answers. They control starting help, not a guaranteed
          solving technique or an exact measure of how hard a map will feel.
        </p>
        <p
          v-if="game.difficulty === 'EXTREME' || game.difficulty === 'GODLIKE'"
        >
          No clue is individually removable under this mode's rules: each
          remaining clue protects either the single answer or, in Extreme, the
          checked step-by-step solving path. A different choice of clues might
          use fewer; these modes can sometimes give the same puzzle. Large maps
          may need retries for up to two minutes.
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
            ? `WORKING... try ${game.job?.tryNumber ?? 1} · ${Math.floor((game.job?.elapsedMillis ?? 0) / 1000)}s / ${generationBudgetSeconds}s`
            : "GENERATE PUZZLE"
        }}
      </button>
      <button
        v-if="game.job"
        class="text-button"
        :disabled="game.cancelling || !game.connected"
        @click="game.cancelGeneration"
      >
        {{ game.cancelling ? "Cancelling..." : "Cancel generation" }}
      </button>
      <p>Every generated puzzle is checked to have exactly one solution.</p>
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
