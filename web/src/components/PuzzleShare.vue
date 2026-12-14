<script setup lang="ts">
import { ref } from "vue";
import { useI18n } from "vue-i18n";

const props = defineProps<{ code: string }>();
const { t } = useI18n();
const message = ref("");
const field = ref<HTMLTextAreaElement>();
async function copy() {
  message.value = "";
  try {
    if (!navigator.clipboard) throw new Error("Clipboard unavailable");
    await navigator.clipboard.writeText(props.code);
    message.value = t("sharing.copied");
  } catch {
    field.value?.focus();
    field.value?.select();
    message.value = t("sharing.copyFailed");
  }
}
</script>

<template>
  <details class="puzzle-share">
    <summary>{{ t("sharing.title") }}</summary>
    <p>{{ t("sharing.description") }}</p>
    <textarea
      ref="field"
      :aria-label="t('sharing.title')"
      :value="code"
      readonly
      rows="3"
      spellcheck="false"
      @focus="field?.select()"
    ></textarea>
    <button type="button" @click="copy">{{ t("sharing.copy") }}</button>
    <p v-if="message" role="status">{{ message }}</p>
  </details>
</template>

<style scoped>
.puzzle-share {
  min-width: 0;
  max-width: 28rem;
}
textarea {
  box-sizing: border-box;
  width: 100%;
  resize: vertical;
  font-family: monospace;
}
</style>
