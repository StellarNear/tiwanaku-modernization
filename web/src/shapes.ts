import type { TileShape } from "./api";
import { t } from "./i18n";

export function shapeLabel(shape: TileShape): string {
  return t(`shape.${shape}`);
}

export function contactRuleDescription(shape: TileShape): string {
  return shape === "SQUARE" || shape === "PENTAGON_CORNERS"
    ? t("rule.contactCorners")
    : t("rule.contactSides");
}
