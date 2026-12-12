import { describe, expect, it } from "vitest";
import { en, fr } from "./messages";
import { boardSizeLabel, i18n } from "./i18n";
import { formatElapsed } from "./historyPresentation";

function keys(messages: object, prefix = ""): string[] {
  return Object.entries(messages).flatMap(([key, value]) =>
    typeof value === "object" && value !== null
      ? keys(value as object, `${prefix}${key}.`)
      : [`${prefix}${key}`],
  );
}

function leaves(messages: object): string[] {
  return Object.values(messages).flatMap((value) =>
    typeof value === "object" && value !== null
      ? leaves(value as object)
      : [String(value)],
  );
}

describe("French translation", () => {
  it("covers exactly the English keys", () => {
    expect(keys(fr).sort()).toEqual(keys(en).sort());
  });

  it("only uses placeholders that exist in English and no reserved characters", () => {
    for (const key of keys(en)) {
      const path = key.split(".");
      const lookup = (root: object) =>
        String(
          path.reduce<unknown>(
            (node, part) => (node as Record<string, unknown>)[part],
            root,
          ),
        );
      const placeholders = (text: string) =>
        (text.match(/\{\w+\}/g) ?? []).sort();
      expect(placeholders(lookup(fr)), key).toEqual(placeholders(lookup(en)));
    }
    for (const text of leaves(fr))
      expect(text.replace(/\{\w+\}/g, "")).not.toMatch(/[{}@$|]/);
  });

  it("renders French labels when the locale is French", () => {
    i18n.global.locale.value = "fr";
    try {
      expect(boardSizeLabel("20x12")).toBe("Titan · 20 × 12");
      expect(i18n.global.t("difficulty.GODLIKE")).toBe("Légendaire");
      expect(formatElapsed(1_500)).toBe("1,5 s");
    } finally {
      i18n.global.locale.value = "en";
    }
  });
});
