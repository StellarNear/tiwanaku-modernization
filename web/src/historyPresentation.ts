import { currentLocale, t } from "./i18n";

export function formatElapsed(milliseconds: number | null) {
  if (milliseconds === null) return t("common.unknown");
  if (milliseconds < 1_000) return t("elapsed.milliseconds", { milliseconds });
  if (milliseconds < 60_000)
    return t("elapsed.seconds", {
      seconds: Number((milliseconds / 1_000).toFixed(1)).toLocaleString(
        currentLocale(),
      ),
    });

  const totalSeconds = Math.floor(milliseconds / 1_000);
  const days = Math.floor(totalSeconds / 86_400);
  const hours = Math.floor((totalSeconds % 86_400) / 3_600);
  const minutes = Math.floor((totalSeconds % 3_600) / 60);
  const seconds = totalSeconds % 60;
  if (days) return t("elapsed.days", { days, hours, minutes, seconds });
  if (hours) return t("elapsed.hours", { hours, minutes, seconds });
  return t("elapsed.minutes", { minutes, seconds });
}
