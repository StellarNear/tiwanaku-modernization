<script setup lang="ts">
import { onMounted, ref, watch } from "vue";
import { useI18n } from "vue-i18n";
import { useDataStore } from "../stores/data";
import type { LocalSettings } from "../dataApi";
import { difficulties, tileShapes } from "../api";
import { shapeLabel } from "../shapes";
import { boardSizeLabel, difficultyLabel, presetSizes } from "../i18n";
const { t } = useI18n();
const data = useDataStore();
const draft = ref<LocalSettings>();
watch(
  () => data.settings,
  (settings) => {
    if (settings) draft.value = { ...settings };
  },
  { immediate: true },
);
onMounted(() => void data.load());
</script>
<template>
  <section class="page-panel">
    <h2>{{ t("settings") }}</h2>
    <p v-if="data.pending" role="status">
      {{ t("settingsView.pending") }}
    </p>
    <p v-if="data.error" role="alert" class="error">{{ data.error }}</p>
    <p v-if="data.message" role="status">{{ data.message }}</p>
    <button :disabled="data.pending" @click="data.load">
      {{ t("settingsView.reload") }}
    </button>
    <form v-if="draft" class="data-form" @submit.prevent="data.save(draft)">
      <label
        >{{ t("language")
        }}<select v-model="draft.locale" :disabled="data.pending">
          <option value="fr">Français</option>
          <option value="en">English</option>
          <option value="de">Deutsch</option>
        </select></label
      >
      <label
        >{{ t("settingsView.theme")
        }}<select v-model="draft.theme" :disabled="data.pending">
          <option value="dark">{{ t("settingsView.themeDark") }}</option>
          <option value="light">{{ t("settingsView.themeLight") }}</option>
          <option value="high-contrast">
            {{ t("settingsView.themeHighContrast") }}
          </option>
        </select></label
      >
      <label
        ><input v-model="draft.reducedDetail" type="checkbox" />{{
          t("settingsView.reducedDetail")
        }}</label
      >
      <label
        >{{ t("settingsView.defaultBoard")
        }}<select v-model="draft.preset">
          <option v-for="size in presetSizes" :key="size" :value="size">
            {{ boardSizeLabel(size) }}
          </option>
        </select></label
      >
      <label
        >{{ t("settingsView.defaultTiles")
        }}<select v-model="draft.shape">
          <option v-for="shape in tileShapes" :key="shape" :value="shape">
            {{ shapeLabel(shape) }}
          </option>
        </select></label
      >
      <label
        >{{ t("settingsView.defaultMaxRegion")
        }}<select v-model.number="draft.maxRegionSize">
          <option v-for="size in [5, 6, 7, 8, 9]" :key="size" :value="size">
            {{ size }}
          </option>
        </select></label
      >
      <label
        >{{ t("settingsView.defaultDifficulty")
        }}<select v-model="draft.difficulty">
          <option
            v-for="difficulty in difficulties"
            :key="difficulty"
            :value="difficulty"
          >
            {{ difficultyLabel(difficulty) }}
          </option>
        </select></label
      >
      <label
        >{{ t("settingsView.currentPlayer")
        }}<input
          v-model="draft.playerTag"
          maxlength="3"
          pattern="[A-Za-z]{0,3}"
      /></label>
      <button type="submit" :disabled="data.pending">
        {{ t("settingsView.save") }}
      </button>
      <p>
        {{ t("settingsView.note") }}
      </p>
    </form>
  </section>
</template>
