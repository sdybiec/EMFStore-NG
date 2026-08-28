import { cleanup, fireEvent, render, screen } from "@testing-library/svelte";
import { afterEach, describe, expect, it, vi } from "vitest";
import ManageLocalData, { formatBytes } from "../src/components/ManageLocalData.svelte";

/**
 * The storage panel is presentational — Connected owns the `WorkspaceAdmin` — so its safety tiering unit-tests with no
 * worker and no server. The property that matters: the sweeps that drop *every* project take two clicks.
 */

const entries = [{ projectId: "alpha", branch: "main", baseVersion: "v1" }];
const report = {
  projectCount: 1,
  projects: [{ projectId: "alpha", snapshotBytes: 2048 }],
  snapshotBytes: 2048,
  registryBytes: 64,
};

afterEach(() => cleanup());

describe("formatBytes", () => {
  it("scales and rounds", () => {
    expect(formatBytes(512)).toBe("512 B");
    expect(formatBytes(2048)).toBe("2.0 KB");
    expect(formatBytes(5 * 1024 * 1024)).toBe("5.0 MB");
    expect(formatBytes(20 * 1024 * 1024)).toBe("20 MB");
  });
});

describe("ManageLocalData", () => {
  it("renders the storage summary", () => {
    render(ManageLocalData, { props: { report, entries, busy: false } });
    expect(screen.getByText("2.0 KB")).toBeDefined();
    expect(screen.getByText("64 B")).toBeDefined();
  });

  it("needs two clicks to forget all, and can be cancelled", async () => {
    const forgetAll = vi.fn();
    const { component } = render(ManageLocalData, { props: { report, entries, busy: false } });
    component.$on("forgetAll", forgetAll);

    await fireEvent.click(screen.getByRole("button", { name: /^forget all$/i }));
    expect(forgetAll).not.toHaveBeenCalled(); // armed, not fired

    await fireEvent.click(screen.getByRole("button", { name: /cancel/i }));
    expect(forgetAll).not.toHaveBeenCalled();

    await fireEvent.click(screen.getByRole("button", { name: /^forget all$/i }));
    await fireEvent.click(screen.getByRole("button", { name: /really forget all/i }));
    expect(forgetAll).toHaveBeenCalledTimes(1);
  });

  it("needs two clicks to factory-reset", async () => {
    const reset = vi.fn();
    const { component } = render(ManageLocalData, { props: { report, entries, busy: false } });
    component.$on("reset", reset);

    await fireEvent.click(screen.getByRole("button", { name: /^factory reset$/i }));
    expect(reset).not.toHaveBeenCalled();
    await fireEvent.click(screen.getByRole("button", { name: /really factory-reset/i }));
    expect(reset).toHaveBeenCalledTimes(1);
  });

  it("clears caches in one click — it drops only derived state", async () => {
    const clearCaches = vi.fn();
    const { component } = render(ManageLocalData, { props: { report, entries, busy: false } });
    component.$on("clearCaches", clearCaches);
    await fireEvent.click(screen.getByRole("button", { name: /clear caches/i }));
    expect(clearCaches).toHaveBeenCalledTimes(1);
  });

  it("disables the destructive controls while an action is in flight", () => {
    render(ManageLocalData, { props: { report, entries, busy: true } });
    expect((screen.getByRole("button", { name: /^forget all$/i }) as HTMLButtonElement).disabled).toBe(true);
    expect((screen.getByRole("button", { name: /^factory reset$/i }) as HTMLButtonElement).disabled).toBe(true);
  });
});
