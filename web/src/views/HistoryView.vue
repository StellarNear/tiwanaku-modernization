<script setup lang="ts">
import { computed, onMounted, ref, watch } from "vue";
import { useI18n } from "vue-i18n";
import type { z } from "zod";
import {
  archiveSchema,
  assignPlayer,
  dataRequest,
  download,
  historySchema,
  outcomeSchema,
  playersFrom,
  previewSchema,
  sourceSchema,
  type HistoryEntry,
} from "../dataApi";
import { loadBootstrap, HttpError } from "../api";
import { useDataStore } from "../stores/data";
import { formatElapsed } from "../historyPresentation";
import PlayerPicker from "../components/PlayerPicker.vue";
import { shapeLabel } from "../shapes";
import { boardSizeLabel, difficultyLabel, presetSizes } from "../i18n";
import { difficulties, tileShapes } from "../api";
const { t, locale } = useI18n();
const settings = useDataStore();
const history = ref<z.infer<typeof historySchema>>();
const busy = ref(false),
  error = ref(""),
  message = ref("");
const player = ref(""),
  mapSize = ref(""),
  shape = ref(""),
  difficulty = ref(""),
  assistance = ref("unassisted"),
  sort = ref("date-desc");
const source = ref(""),
  format = ref("legacy"),
  restoreSettings = ref(false);
const preview = ref<z.infer<typeof previewSchema>>();
const playerOptions = ref<string[]>([]);
const pickerPlayers = ref<string[]>([]);
const knownSizes = ref<string[]>([]);
const editing = ref<string>();
const sizeOptions = computed(() => [
  ...presetSizes.map((value) => ({ value, label: boardLabel(value) })),
  ...knownSizes.value
    .filter((size) => !(presetSizes as readonly string[]).includes(size))
    .map((size) => ({ value: size, label: boardLabel(size) })),
]);
function accuracy(entry: HistoryEntry) {
  return entry.legacyAccuracy === null ? "—" : `${entry.legacyAccuracy}%`;
}
function boardLabel(size: string) {
  return boardSizeLabel(size);
}
watch(
  [player, mapSize, shape, difficulty, assistance, sort],
  () => void refresh(),
);
watch([source, format], () => {
  preview.value = undefined;
});
function failure(reason: unknown, mutation = false) {
  error.value =
    reason instanceof Error ? reason.message : t("historyView.operationFailed");
  if (mutation && (!(reason instanceof HttpError) || reason.status >= 500))
    error.value += t("historyView.outcomeUnknown");
}
async function operation(action: () => Promise<void>, mutation = false) {
  if (busy.value) return;
  busy.value = true;
  error.value = "";
  message.value = "";
  try {
    await action();
  } catch (reason) {
    failure(reason, mutation);
  } finally {
    busy.value = false;
  }
}
async function fetchHistory() {
  const filters = {
    player: player.value,
    mapSize: mapSize.value,
    scoring: "",
    assistance: assistance.value,
    sort: sort.value,
    shape: shape.value,
    difficulty: difficulty.value,
  };
  const query = new URLSearchParams(filters);
  const allPlayersQuery = new URLSearchParams({
    player: "",
    mapSize: "",
    scoring: "",
    assistance: "",
    sort: "date-desc",
  });
  const filteredRequest = dataRequest(
    `/api/v1/history?${query}`,
    historySchema,
  );
  const allPlayersRequest =
    player.value ||
    mapSize.value ||
    shape.value ||
    difficulty.value ||
    assistance.value ||
    sort.value !== "date-desc"
      ? dataRequest(`/api/v1/history?${allPlayersQuery}`, historySchema)
      : filteredRequest;
  const [filtered, allPlayers] = await Promise.all([
    filteredRequest,
    allPlayersRequest,
  ]);
  history.value = filtered;
  playerOptions.value = [
    ...new Set(
      allPlayers.entries
        .map((entry) => entry.playerTag?.trim() ?? "")
        .filter(Boolean),
    ),
  ].sort((first, second) => first.localeCompare(second));
  pickerPlayers.value = playersFrom(allPlayers.entries, [
    settings.settings?.playerTag ?? "",
  ]);
  knownSizes.value = [
    ...new Set(allPlayers.entries.map((entry) => entry.mapSize)),
  ].sort();
}
let refreshAgain = false;
async function refresh(): Promise<void> {
  if (busy.value) {
    refreshAgain = true;
    return;
  }
  await operation(fetchHistory);
  if (refreshAgain) {
    refreshAgain = false;
    return refresh();
  }
}
function assign(entry: HistoryEntry, tag: string) {
  editing.value = undefined;
  return operation(async () => {
    await assignPlayer(entry.recordId, tag);
    await fetchHistory();
    message.value = tag
      ? t("historyView.assigned", { tag })
      : t("historyView.playerRemoved");
  }, true);
}
function remove(entry: HistoryEntry) {
  if (!window.confirm(t("historyView.confirmDelete"))) return;
  return operation(async () => {
    await dataRequest(
      `/api/v1/history/${entry.recordId}?confirmed=true`,
      historySchema,
      { method: "DELETE" },
    );
    await fetchHistory();
    message.value = t("historyView.deleted");
  }, true);
}
function exportData() {
  return operation(async () => {
    const archive = await dataRequest("/api/v1/data/export", archiveSchema);
    await download(
      JSON.stringify(archive),
      `tiwanaku-history-${Date.now()}.json`,
    );
    message.value = t("historyView.exported");
  });
}
function physicalBackup() {
  if (!window.confirm(t("historyView.confirmBackup"))) return;
  return operation(async () => {
    const bootstrap = await loadBootstrap();
    const response = await fetch("/api/v1/data/backup?confirmed=true", {
      method: "POST",
      headers: { "X-Tiwanaku-Token": bootstrap.requestToken },
      signal: AbortSignal.timeout(30_000),
    });
    if (!response.ok)
      throw new Error(
        t("historyView.backupFailed", { status: response.status }),
      );
    const blob = await response.blob();
    await download(
      blob,
      `tiwanaku-backup-${Date.now()}.zip`,
      "application/zip",
    );
    message.value = t("historyView.backupDownloaded");
  }, true);
}
function previewImport() {
  return operation(async () => {
    preview.value = await dataRequest("/api/v1/data/preview", previewSchema, {
      method: "POST",
      body: JSON.stringify({ source: source.value, format: format.value }),
    });
  });
}
function importData() {
  const current = preview.value;
  if (
    !current ||
    !window.confirm(
      `${t("historyView.confirmImport", {
        valid: current.entries.length,
        rejected: current.rejected.length,
      })} ${
        restoreSettings.value
          ? t("historyView.confirmImportSettings")
          : t("historyView.confirmImportKeep")
      }`,
    )
  )
    return;
  return operation(async () => {
    const outcome = await dataRequest("/api/v1/data/import", outcomeSchema, {
      method: "POST",
      body: JSON.stringify({
        source: source.value,
        format: format.value,
        fingerprint: current.fingerprint,
        confirmed: true,
        restoreSettings: restoreSettings.value && format.value === "logical",
      }),
    });
    await fetchHistory();
    if (restoreSettings.value) await settings.load();
    message.value = t("historyView.imported", {
      count: outcome.imported,
      already: outcome.alreadyImported
        ? t("historyView.alreadyImportedNote")
        : "",
      rejected: outcome.rejected.length,
      fingerprint: outcome.fingerprint,
    });
  }, true);
}
async function fileInput(event: Event) {
  const file = (event.target as HTMLInputElement).files?.[0];
  if (!file) return;
  await operation(async () => {
    if (file.size > 4_000_000) throw new Error(t("historyView.fileTooLarge"));
    source.value = await file.text();
  });
}
function desktop() {
  if (!window.confirm(t("historyView.confirmDesktop"))) return;
  return operation(async () => {
    source.value = (
      await dataRequest(
        "/api/v1/data/desktop-preview?confirmed=true",
        sourceSchema,
        { method: "POST" },
      )
    ).source;
    format.value = "legacy";
    message.value = t("historyView.desktopLoaded");
  });
}
function sameOrigin() {
  if (!window.confirm(t("historyView.confirmOrigin"))) return;
  return operation(async () => {
    const raw = localStorage.getItem(
      "pref:app:TiwanakuScoreboard:scoreboard_resultss",
    );
    if (raw === null) throw new Error(t("historyView.noOriginKey"));
    source.value = raw;
    format.value = "legacy";
  });
}
function rawBackup() {
  const fingerprint = preview.value?.fingerprint;
  if (!fingerprint) return;
  return operation(async () => {
    const raw = await dataRequest(
      `/api/v1/data/imports/${fingerprint}`,
      sourceSchema,
    );
    await download(
      raw.source,
      `tiwanaku-import-${fingerprint}.txt`,
      "text/plain",
    );
  });
}
onMounted(() => void refresh());
</script>
<template>
  <section class="page-panel history-panel">
    <h2>{{ t("history") }}</h2>
    <div
      class="play-toolbar leaderboard-tabs"
      :aria-label="t('historyView.leaderboard')"
    >
      <button
        :aria-pressed="assistance === 'unassisted'"
        @click="assistance = 'unassisted'"
      >
        {{ t("historyView.hallOfFame") }}
      </button>
      <button
        :aria-pressed="assistance === 'assisted'"
        @click="assistance = 'assisted'"
      >
        {{ t("historyView.hallOfShame") }}
      </button>
      <button :aria-pressed="assistance === ''" @click="assistance = ''">
        {{ t("historyView.allBoard") }}
      </button>
    </div>
    <p>
      {{
        assistance === ""
          ? t("historyView.allDescription")
          : assistance === "assisted"
            ? t("historyView.assistedDescription")
            : t("historyView.pureDescription")
      }}
    </p>
    <p v-if="busy" role="status">{{ t("historyView.busy") }}</p>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="message" role="status">{{ message }}</p>
    <form class="history-filters" @submit.prevent="refresh">
      <label
        >{{ t("historyView.playerFilter")
        }}<select v-model="player" :aria-label="t('historyView.playerFilter')">
          <option value="">{{ t("historyView.allPlayers") }}</option>
          <option v-for="name in playerOptions" :key="name" :value="name">
            {{ name }}
          </option>
        </select></label
      >
      <label
        >{{ t("historyView.boardFilter")
        }}<select v-model="mapSize" :aria-label="t('historyView.boardFilter')">
          <option value="">{{ t("historyView.allBoards") }}</option>
          <option
            v-for="size in sizeOptions"
            :key="size.value"
            :value="size.value"
          >
            {{ size.label }}
          </option>
        </select></label
      >
      <label
        >{{ t("historyView.tilesFilter")
        }}<select v-model="shape" :aria-label="t('historyView.tilesFilter')">
          <option value="">{{ t("historyView.allTiles") }}</option>
          <option v-for="tile in tileShapes" :key="tile" :value="tile">
            {{ shapeLabel(tile) }}
          </option>
        </select></label
      >
      <label
        >{{ t("historyView.difficultyFilter")
        }}<select
          v-model="difficulty"
          :aria-label="t('historyView.difficultyFilter')"
        >
          <option value="">{{ t("historyView.allDifficulties") }}</option>
          <option v-for="mode in difficulties" :key="mode" :value="mode">
            {{ difficultyLabel(mode) }}
          </option>
          <option value="unknown">{{ t("historyView.unknownLegacy") }}</option>
        </select></label
      >
      <label
        >{{ t("historyView.sort")
        }}<select v-model="sort" :aria-label="t('historyView.sort')">
          <option value="date-desc">{{ t("historyView.newest") }}</option>
          <option value="date-asc">{{ t("historyView.oldest") }}</option>
          <option value="time-asc">{{ t("historyView.fastest") }}</option>
          <option value="time-desc">{{ t("historyView.slowest") }}</option>
        </select></label
      >
    </form>
    <div
      v-if="history"
      class="history-summary"
      :aria-label="t('historyView.summary')"
    >
      <div>
        <span>{{ t("historyView.games") }}</span
        ><strong>{{
          t("historyView.results", { count: history.summary.count })
        }}</strong>
      </div>
      <div>
        <span>{{ t("historyView.totalTime") }}</span
        ><strong>{{ formatElapsed(history.summary.elapsedSum) }}</strong>
      </div>
      <div>
        <span>{{ t("historyView.meanAccuracy") }}</span
        ><strong>{{
          history.summary.legacyAccuracyMean === null
            ? "—"
            : `${history.summary.legacyAccuracyMean.toLocaleString(locale, { minimumFractionDigits: 1, maximumFractionDigits: 1 })}%`
        }}</strong>
      </div>
    </div>
    <p v-if="history && !history.entries.length">
      {{ t("historyView.noMatches") }}
    </p>
    <div v-if="history?.entries.length" class="history-table-wrap">
      <table class="history-table">
        <caption>
          {{
            t("historyView.caption")
          }}
        </caption>
        <thead>
          <tr>
            <th>{{ t("historyView.colPlayer") }}</th>
            <th>{{ t("historyView.colBoard") }}</th>
            <th>{{ t("historyView.colTiles") }}</th>
            <th>{{ t("historyView.colDifficulty") }}</th>
            <th class="num">{{ t("historyView.colMaxRegion") }}</th>
            <th class="num">{{ t("historyView.colTime") }}</th>
            <th class="num">{{ t("historyView.colAccuracy") }}</th>
            <th class="num">{{ t("historyView.colClicks") }}</th>
            <th>{{ t("historyView.colDate") }}</th>
            <th>
              <span class="visually-hidden">{{
                t("historyView.colActions")
              }}</span>
            </th>
          </tr>
        </thead>
        <tbody>
          <tr
            v-for="entry in history.entries"
            :key="entry.recordId"
            :data-record-id="entry.recordId"
          >
            <td class="history-player">
              <PlayerPicker
                v-if="editing === entry.recordId"
                :current="entry.playerTag ?? ''"
                :players="pickerPlayers"
                :disabled="busy"
                :label="t('historyView.playerForResult')"
                @pick="assign(entry, $event)"
              />
              <button
                v-else
                class="saved-player"
                :class="{ unknown: !entry.playerTag }"
                :title="t('historyView.changePlayer')"
                :disabled="busy"
                @click="editing = entry.recordId"
              >
                {{ entry.playerTag || t("common.na") }}
              </button>
            </td>
            <td>
              <strong>{{ boardLabel(entry.mapSize) }}</strong>
            </td>
            <td>
              {{ shapeLabel(entry.puzzleSettings?.shape ?? "SQUARE") }}
            </td>
            <td>{{ difficultyLabel(entry.puzzleSettings?.difficulty) }}</td>
            <td class="num">
              {{ entry.puzzleSettings?.maxRegionSize ?? "—" }}
            </td>
            <td class="num">
              <strong>{{ formatElapsed(entry.elapsedMillis) }}</strong>
            </td>
            <td class="num">{{ accuracy(entry) }}</td>
            <td class="num">
              {{
                entry.totalClicks === null
                  ? "—"
                  : `${entry.totalClicks} / ${entry.totalMissClicks}`
              }}
            </td>
            <td class="history-date">
              {{
                entry.completedMillis === null
                  ? "—"
                  : new Date(entry.completedMillis).toLocaleString(locale, {
                      dateStyle: "short",
                      timeStyle: "short",
                    })
              }}
            </td>
            <td>
              <button
                class="icon-button"
                :disabled="busy"
                :aria-label="t('historyView.deleteEntry')"
                :title="t('historyView.deleteEntry')"
                @click="remove(entry)"
              >
                ✕
              </button>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
    <h3>{{ t("historyView.backupsTitle") }}</h3>
    <div class="play-toolbar">
      <button :disabled="busy" @click="exportData">
        {{ t("historyView.exportData") }}</button
      ><button :disabled="busy" @click="physicalBackup">
        {{ t("historyView.fullBackup") }}
      </button>
    </div>
    <p>
      {{ t("historyView.backupNote") }}
    </p>
    <div class="data-form">
      <label
        >{{ t("historyView.importFormat")
        }}<select v-model="format" :disabled="busy">
          <option value="legacy">{{ t("historyView.formatLegacy") }}</option>
          <option value="logical">{{ t("historyView.formatLogical") }}</option>
        </select></label
      >
      <label
        >{{ t("historyView.importFile")
        }}<input type="file" :disabled="busy" @change="fileInput"
      /></label>
      <label
        >{{ t("historyView.importSource")
        }}<textarea
          v-model="source"
          :disabled="busy"
          maxlength="4000000"
          rows="5"
        ></textarea>
      </label>
      <div class="play-toolbar">
        <button :disabled="busy" @click="desktop">
          {{ t("historyView.previewDesktop") }}</button
        ><button :disabled="busy" @click="sameOrigin">
          {{ t("historyView.readOrigin") }}</button
        ><button :disabled="busy || !source" @click="previewImport">
          {{ t("historyView.previewImport") }}
        </button>
      </div>
      <template v-if="preview">
        <p class="import-preview">
          {{
            t("historyView.previewSummary", {
              valid: preview.entries.length,
              rejected: preview.rejected.length,
            })
          }}
          {{
            preview.alreadyImported
              ? t("historyView.alreadyImported")
              : t("historyView.notImported")
          }}
        </p>
        <ul>
          <li v-for="rejection in preview.rejected" :key="rejection">
            {{ rejection }}
          </li>
        </ul>
        <p v-for="entry in preview.entries.slice(0, 10)" :key="entry.recordId">
          {{ entry.mapSize }} ·
          {{ entry.playerTag ?? t("historyView.anonymous") }} ·
          {{ entry.elapsedMillis ?? t("historyView.unknownTime") }} ms ·
          {{ entry.scoringVersion }}
        </p>
        <label v-if="format === 'logical'"
          ><input v-model="restoreSettings" type="checkbox" />{{
            t("historyView.replaceSettings")
          }}</label
        >
        <button :disabled="busy" @click="importData">
          {{ t("historyView.confirmImportButton") }}
        </button>
        <button :disabled="busy" @click="rawBackup">
          {{ t("historyView.downloadRaw") }}
        </button>
      </template>
    </div>
    <p>
      {{ t("historyView.remoteNote") }}
    </p>
  </section>
</template>
