import { ref } from "vue";
import { defineStore } from "pinia";
import {
  dataRequest,
  settingsSnapshotSchema,
  type LocalSettings,
} from "../dataApi";
import { HttpError } from "../api";
import { t } from "../i18n";

export const useDataStore = defineStore("data", () => {
  const settings = ref<LocalSettings>();
  const revision = ref(0);
  const pending = ref(false);
  const error = ref("");
  const message = ref("");
  async function load() {
    if (pending.value) return;
    pending.value = true;
    error.value = "";
    try {
      const saved = await dataRequest(
        "/api/v1/settings",
        settingsSnapshotSchema,
      );
      settings.value = saved.settings;
      revision.value = saved.revision;
    } catch (reason) {
      error.value =
        reason instanceof Error
          ? reason.message
          : t("store.settingsLoadFailed");
    } finally {
      pending.value = false;
    }
  }
  async function save(next: LocalSettings) {
    if (pending.value) return;
    pending.value = true;
    error.value = "";
    message.value = "";
    try {
      const saved = await dataRequest(
        "/api/v1/settings",
        settingsSnapshotSchema,
        {
          method: "POST",
          body: JSON.stringify({ revision: revision.value, settings: next }),
        },
      );
      settings.value = saved.settings;
      revision.value = saved.revision;
      message.value = t("store.settingsSaved");
    } catch (reason) {
      error.value =
        reason instanceof Error
          ? reason.message
          : t("store.settingsSaveFailed");
      if (!(reason instanceof HttpError) || reason.status >= 500)
        error.value += t("store.settingsOutcomeUnknown");
    } finally {
      pending.value = false;
    }
  }
  let queued: Partial<LocalSettings> | undefined;
  let remembering = false;
  // Read through a function: edits queued while awaiting are invisible to TS narrowing.
  const later = (): Partial<LocalSettings> => queued ?? {};
  /** Silently persists the last setup choices; rapid edits are coalesced into sequential saves. */
  async function remember(changes: Partial<LocalSettings>) {
    const current = settings.value;
    if (!current) return;
    const keys = Object.keys(changes) as (keyof LocalSettings)[];
    if (!queued && keys.every((key) => current[key] === changes[key])) return;
    queued = { ...queued, ...changes };
    if (remembering) return;
    remembering = true;
    try {
      let retried = false;
      while (queued && settings.value) {
        const sending: Partial<LocalSettings> = queued;
        queued = undefined;
        try {
          const saved = await dataRequest(
            "/api/v1/settings",
            settingsSnapshotSchema,
            {
              method: "POST",
              body: JSON.stringify({
                revision: revision.value,
                settings: { ...settings.value, ...sending },
              }),
            },
          );
          revision.value = saved.revision;
          // Keep choices made during the request so watchers never see them revert.
          settings.value = { ...saved.settings, ...later() };
        } catch (reason) {
          if (
            retried ||
            !(reason instanceof HttpError) ||
            reason.status !== 409
          )
            return;
          retried = true;
          const latest = await dataRequest(
            "/api/v1/settings",
            settingsSnapshotSchema,
          );
          revision.value = latest.revision;
          settings.value = { ...latest.settings, ...sending, ...later() };
          queued = { ...sending, ...later() };
        }
      }
    } catch {
      // Remembering setup choices is best effort; the game itself is unaffected.
    } finally {
      remembering = false;
    }
  }
  return { settings, revision, pending, error, message, load, save, remember };
});
