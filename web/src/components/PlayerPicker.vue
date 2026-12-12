<script setup lang="ts">
import { computed, ref } from "vue";
import { useI18n } from "vue-i18n";
import { playerTagPattern } from "../dataApi";

const props = defineProps<{
  current: string;
  players: string[];
  disabled?: boolean;
  label?: string;
}>();
const emit = defineEmits<{ pick: [tag: string] }>();
const { t } = useI18n();
const NEW = "__new__";
const adding = ref(false);
const draft = ref("");
const options = computed(() =>
  [...new Set([...props.players, props.current.toUpperCase()])].filter((tag) =>
    playerTagPattern.test(tag),
  ),
);
const draftValid = computed(() => playerTagPattern.test(draft.value));
function change(event: Event) {
  const value = (event.target as HTMLSelectElement).value;
  if (value === NEW) {
    adding.value = true;
    draft.value = "";
    return;
  }
  adding.value = false;
  emit("pick", value);
}
function confirmNew() {
  if (!draftValid.value) return;
  emit("pick", draft.value.toUpperCase());
  adding.value = false;
}
</script>

<template>
  <span class="player-picker">
    <select
      :aria-label="label ?? t('common.player')"
      :value="adding ? NEW : current.toUpperCase()"
      :disabled="disabled"
      @change="change"
    >
      <option value="">{{ t("common.na") }}</option>
      <option v-for="tag in options" :key="tag" :value="tag">{{ tag }}</option>
      <option :value="NEW">{{ t("picker.addNew") }}</option>
    </select>
    <form v-if="adding" class="player-new" @submit.prevent="confirmNew">
      <input
        v-model="draft"
        :aria-label="t('picker.newTag')"
        maxlength="3"
        placeholder="ABC"
        autofocus
      />
      <button :disabled="disabled || !draftValid">{{ t("common.add") }}</button>
      <button type="button" @click="adding = false">
        {{ t("common.cancel") }}
      </button>
    </form>
  </span>
</template>
