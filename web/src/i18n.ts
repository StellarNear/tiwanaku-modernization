import { createI18n } from "vue-i18n";
import { en, fr } from "./messages";

export const i18n = createI18n({
  legacy: false,
  locale: "fr",
  fallbackLocale: "en",
  // German only translates the navigation; everything else falls back to English on purpose.
  missingWarn: false,
  fallbackWarn: false,
  messages: {
    fr,
    en,
    de: {
      setup: "Neues Rätsel",
      play: "Spielen",
      history: "Verlauf",
      settings: "Einstellungen",
      reconnect: "Neu verbinden",
      connecting: "Verbindung...",
      connected: "JAVA-SERVER VERBUNDEN",
      disconnected: "SERVER GETRENNT",
      language: "Sprache",
      skip: "Zum Inhalt",
      noGame: "Kein Spiel geöffnet. Erstelle ein neues Rätsel.",
      notFound: "Seite nicht gefunden.",
    },
  },
});

export const t = i18n.global.t;

export function currentLocale(): string {
  return i18n.global.locale.value;
}

export function difficultyLabel(difficulty: string | null | undefined) {
  return difficulty ? t(`difficulty.${difficulty}`) : "—";
}

export const presetSizes = [
  "3x3",
  "4x4",
  "5x5",
  "7x5",
  "9x5",
  "15x10",
  "20x12",
] as const;

/** "Tiny · 3 × 3" for presets; other sizes keep their raw "6x4" key. */
export function boardSizeLabel(size: string) {
  if (size === "TITAN") return t("preset.legacyTitan");
  if (!(presetSizes as readonly string[]).includes(size)) return size;
  const [columns, rows] = size.split("x");
  return `${t(`preset.${size}`)} · ${columns} × ${rows}`;
}
