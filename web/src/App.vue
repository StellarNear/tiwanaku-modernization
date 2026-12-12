<script setup lang="ts">
import { onMounted, onUnmounted, watch } from "vue";
import { useI18n } from "vue-i18n";
import { useGameStore } from "./stores/game";
import { useDataStore } from "./stores/data";
import { useRoute } from "vue-router";

const route = useRoute();
const game = useGameStore();
const data = useDataStore();
const { t, locale } = useI18n();
watch(
  () => game.connected,
  (connected) => {
    if (connected) void data.load();
  },
);
watch(
  () => data.settings,
  (settings) => {
    if (!settings) return;
    locale.value = settings.locale;
    document.documentElement.lang = settings.locale;
    document.documentElement.dataset.theme = settings.theme;
    document.documentElement.dataset.reducedDetail = String(
      settings.reducedDetail,
    );
    game.preset = settings.preset;
    game.maxRegionSize = settings.maxRegionSize;
    game.difficulty = settings.difficulty;
    game.shape = settings.shape;
  },
);
let refreshTimer: number | undefined;
let displayTimer: number | undefined;
onMounted(() => {
  void game.connect();
  refreshTimer = window.setInterval(() => void game.heartbeat(), 5_000);
  displayTimer = window.setInterval(game.tick, 1_000);
});
onUnmounted(() => {
  window.clearInterval(refreshTimer);
  window.clearInterval(displayTimer);
});
</script>

<template>
  <div
    class="shell"
    :class="{
      'play-shell': route.path === '/play',
      'setup-shell': route.path === '/setup',
    }"
  >
    <a class="skip-link" href="#content">{{ t("skip") }}</a>
    <header class="topbar">
      <RouterLink class="wordmark" to="/setup" :aria-label="t('app.homeLabel')"
        >TIWANAKU<span> / LOCAL</span></RouterLink
      >
      <div class="connection" :class="{ offline: !game.connected }">
        <span class="connection-dot"></span>
        {{ t(game.connected ? "connected" : "disconnected") }}
      </div>
    </header>
    <nav :aria-label="t('app.mainNavigation')">
      <RouterLink
        v-for="name in ['setup', 'play', 'history', 'settings']"
        :key="name"
        :to="`/${name}`"
        >{{ t(name) }}</RouterLink
      >
    </nav>
    <section class="intro">
      <div class="eyebrow">{{ t("app.eyebrow") }}</div>
      <h1>
        {{ t("app.titleLine1") }}<br /><em>{{ t("app.titleLine2") }}</em>
      </h1>
      <p>{{ t("app.introLine1") }}<br />{{ t("app.introLine2") }}</p>
    </section>
    <div class="server-status" aria-live="polite">
      <p v-if="data.error" class="error" role="alert">{{ data.error }}</p>
      <p role="status">{{ game.statusMessage }}</p>
      <p v-if="game.errorMessage" class="error" role="alert">
        {{ game.errorMessage }}
      </p>
      <button
        v-if="!game.connected"
        :disabled="game.connecting || game.pending"
        @click="game.connect"
      >
        {{ t(game.connecting ? "connecting" : "reconnect") }}
      </button>
      <button
        v-if="game.outcomeUnknown && game.connected"
        :disabled="game.pending"
        @click="game.resolvePending"
      >
        {{ t("app.resolvePending") }}
      </button>
    </div>
    <main id="content" tabindex="-1"><RouterView /></main>
    <footer>
      <span>{{ t("app.footerValidated") }}</span
      ><span>{{ t("app.footerJava") }}</span>
    </footer>
  </div>
</template>
