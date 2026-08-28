import { cleanup, fireEvent, render, screen } from "@testing-library/vue";
import { afterEach, describe, expect, it } from "vitest";
import ManageLocalData from "../src/components/ManageLocalData.vue";
import { formatBytes } from "../src/format";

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
const props = { report, entries, busy: false };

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
    render(ManageLocalData, { props });
    expect(screen.getByText("2.0 KB")).toBeDefined();
    expect(screen.getByText("64 B")).toBeDefined();
  });

  it("needs two clicks to forget all, and can be cancelled", async () => {
    const { emitted } = render(ManageLocalData, { props });

    await fireEvent.click(screen.getByRole("button", { name: /^forget all$/i }));
    expect(emitted().forgetAll).toBeUndefined(); // armed, not fired

    await fireEvent.click(screen.getByRole("button", { name: /cancel/i }));
    expect(emitted().forgetAll).toBeUndefined();

    await fireEvent.click(screen.getByRole("button", { name: /^forget all$/i }));
    await fireEvent.click(screen.getByRole("button", { name: /really forget all/i }));
    expect(emitted().forgetAll).toHaveLength(1);
  });

  it("needs two clicks to factory-reset", async () => {
    const { emitted } = render(ManageLocalData, { props });

    await fireEvent.click(screen.getByRole("button", { name: /^factory reset$/i }));
    expect(emitted().reset).toBeUndefined();
    await fireEvent.click(screen.getByRole("button", { name: /really factory-reset/i }));
    expect(emitted().reset).toHaveLength(1);
  });

  it("clears caches in one click — it drops only derived state", async () => {
    const { emitted } = render(ManageLocalData, { props });
    await fireEvent.click(screen.getByRole("button", { name: /clear caches/i }));
    expect(emitted().clearCaches).toHaveLength(1);
  });

  it("disables the destructive controls while an action is in flight", () => {
    render(ManageLocalData, { props: { ...props, busy: true } });
    expect((screen.getByRole("button", { name: /^forget all$/i }) as HTMLButtonElement).disabled).toBe(true);
    expect((screen.getByRole("button", { name: /^factory reset$/i }) as HTMLButtonElement).disabled).toBe(true);
  });
});
