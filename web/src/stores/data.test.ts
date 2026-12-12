import { beforeEach, describe, expect, it, vi } from "vitest";
import { createPinia, setActivePinia } from "pinia";
import { useDataStore } from "./data";
import { bootstrapFixture } from "../testFixtures";

const settings = {
  locale: "en",
  theme: "light",
  reducedDetail: false,
  showConflicts: false,
  preset: "7x5",
  maxRegionSize: 5,
  difficulty: "EASY",
  playerTag: "",
  shape: "SQUARE",
};
const fetchMock = vi.fn<typeof fetch>();
beforeEach(() => {
  setActivePinia(createPinia());
  vi.stubGlobal("fetch", fetchMock);
  fetchMock.mockReset();
});
async function loaded() {
  fetchMock
    .mockResolvedValueOnce(Response.json(bootstrapFixture))
    .mockResolvedValueOnce(Response.json({ revision: 0, settings }));
  const data = useDataStore();
  await data.load();
  return data;
}
describe("durable settings reconciliation", () => {
  it("uses acknowledged normalized settings and an expected revision", async () => {
    const data = await loaded();
    fetchMock
      .mockResolvedValueOnce(Response.json(bootstrapFixture))
      .mockResolvedValueOnce(
        Response.json({
          revision: 1,
          settings: { ...settings, playerTag: "ABC" },
        }),
      );
    await data.save({ ...data.settings!, playerTag: "abc" });
    expect(data.revision).toBe(1);
    expect(data.settings?.playerTag).toBe("ABC");
    expect(
      JSON.parse(String(fetchMock.mock.calls.at(-1)?.[1]?.body)).revision,
    ).toBe(0);
  });
  it("does not optimistically replace settings after a lost response and reloads committed state", async () => {
    const data = await loaded();
    fetchMock
      .mockResolvedValueOnce(Response.json(bootstrapFixture))
      .mockRejectedValueOnce(new TypeError("response lost"));
    await data.save({ ...data.settings!, playerTag: "ABC" });
    expect(data.settings?.playerTag).toBe("");
    expect(data.error).toContain("outcome may be unknown");
    fetchMock
      .mockResolvedValueOnce(Response.json(bootstrapFixture))
      .mockResolvedValueOnce(
        Response.json({
          revision: 1,
          settings: { ...settings, playerTag: "ABC" },
        }),
      );
    await data.load();
    expect(data.settings?.playerTag).toBe("ABC");
  });
  it("keeps a stale-revision failure explicit until the user reloads", async () => {
    const data = await loaded();
    fetchMock
      .mockResolvedValueOnce(Response.json(bootstrapFixture))
      .mockResolvedValueOnce(
        Response.json(
          { detail: "Settings changed in another tab" },
          { status: 409 },
        ),
      );
    await data.save({ ...data.settings!, playerTag: "XYZ" });
    expect(data.error).toBe("Settings changed in another tab");
    expect(data.revision).toBe(0);
    expect(data.settings?.playerTag).toBe("");
  });
});
describe("remembered setup choices", () => {
  function body(call: number) {
    return JSON.parse(String(fetchMock.mock.calls[call]?.[1]?.body)) as {
      revision: number;
      settings: typeof settings;
    };
  }
  it("skips unchanged choices and coalesces edits made during a save", async () => {
    const data = await loaded();
    fetchMock.mockClear();
    await data.remember({ preset: "7x5", difficulty: "EASY" });
    expect(fetchMock).not.toHaveBeenCalled();
    fetchMock.mockImplementation(async (_input, init) => {
      const sent = JSON.parse(String(init?.body ?? "{}")) as {
        revision?: number;
        settings?: typeof settings;
      };
      return sent.settings
        ? Response.json({
            revision: sent.revision! + 1,
            settings: sent.settings,
          })
        : Response.json(bootstrapFixture);
    });
    const first = data.remember({ preset: "9x5" });
    void data.remember({ difficulty: "HARD" });
    void data.remember({ maxRegionSize: 7 });
    await first;
    await vi.waitFor(() => expect(data.revision).toBe(2));
    const posts = fetchMock.mock.calls
      .map((_, index) => index)
      .filter((index) => fetchMock.mock.calls[index]?.[1]?.method === "POST");
    expect(posts).toHaveLength(2);
    expect(body(posts[1]!)).toMatchObject({
      revision: 1,
      settings: { preset: "9x5", difficulty: "HARD", maxRegionSize: 7 },
    });
    expect(data.settings).toMatchObject({
      preset: "9x5",
      difficulty: "HARD",
      maxRegionSize: 7,
    });
  });
  it("retries once on a stale revision without clobbering other settings", async () => {
    const data = await loaded();
    fetchMock.mockReset();
    fetchMock
      .mockResolvedValueOnce(Response.json(bootstrapFixture))
      .mockResolvedValueOnce(
        Response.json({ detail: "stale" }, { status: 409 }),
      )
      .mockResolvedValueOnce(Response.json(bootstrapFixture))
      .mockResolvedValueOnce(
        Response.json({
          revision: 4,
          settings: { ...settings, theme: "dark" },
        }),
      )
      .mockResolvedValueOnce(Response.json(bootstrapFixture))
      .mockImplementationOnce(async (_input, init) =>
        Response.json({
          revision: 5,
          settings: JSON.parse(String(init?.body)).settings,
        }),
      );
    await data.remember({ difficulty: "MEDIUM" });
    expect(body(5)).toMatchObject({
      revision: 4,
      settings: { theme: "dark", difficulty: "MEDIUM" },
    });
    expect(data.revision).toBe(5);
    expect(data.error).toBe("");
  });
});
