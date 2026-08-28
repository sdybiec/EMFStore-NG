import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/vue";
import { afterEach, describe, expect, it } from "vitest";
import type { WorkspaceFacade } from "@vellum/client";
import EditPanel from "../src/components/EditPanel.vue";
import { stringTargets } from "../src/targets";

/**
 * The edit panel takes an already-opened facade, so the whole record → commit loop tests with no worker and no engine.
 * A base+pending fake is enough: what is under test is the panel's use of the adapter's workspace composable.
 */

/** Base + pending, enough for the working reads to reflect the edit verbs. */
class FakeFacade {
  private ops: unknown[] = [];
  version = "v0";
  committed: string[] = [];
  constructor(private base: unknown) {}
  async project(): Promise<unknown> {
    return this.base;
  }
  async pending(): Promise<unknown[]> {
    return this.ops.slice();
  }
  async hasPending(): Promise<boolean> {
    return this.ops.length > 0;
  }
  async baseVersion(): Promise<string> {
    return this.version;
  }
  async edit(ops: unknown[]): Promise<void> {
    this.ops.push(...ops);
  }
  async commitWithRebase(message: string): Promise<{ phase: string; commit: { status: string; version: string } }> {
    this.committed.push(message);
    this.ops = [];
    this.version = "v1";
    return { phase: "commit", commit: { status: "COMMITTED", version: this.version } };
  }
  async refresh(): Promise<void> {}
}
const asFacade = (f: FakeFacade) => f as unknown as WorkspaceFacade;

const project = { elements: [{ id: "book", attributes: { title: { k: "s", v: "orig" }, isbn: { k: "i", v: 5 } } }] };

afterEach(() => cleanup());

describe("stringTargets", () => {
  it("finds string attributes and ignores other value kinds", () => {
    expect(stringTargets(project)).toEqual([{ element: "book", feature: "title", current: "orig" }]);
  });

  it("is safe on a null or shapeless project", () => {
    expect(stringTargets(null)).toEqual([]);
    expect(stringTargets({})).toEqual([]);
  });
});

describe("EditPanel", () => {
  it("records an edit and then commits it with rebase", async () => {
    const facade = new FakeFacade(project);
    render(EditPanel, { props: { facade: asFacade(facade) } });

    await waitFor(() => expect(screen.getByText(/base v0/)).toBeDefined());
    const record = screen.getByRole("button", { name: /record edit/i }) as HTMLButtonElement;
    expect(record.disabled).toBe(true); // unchanged value → nothing to record

    await fireEvent.update(screen.getByLabelText(/new value/i), "changed");
    await waitFor(() => expect(record.disabled).toBe(false));
    await fireEvent.click(record);

    await waitFor(() => expect(screen.getByText(/1 pending/)).toBeDefined());

    await fireEvent.click(screen.getByRole("button", { name: /commit \(rebase\)/i }));
    await waitFor(() => expect(facade.committed).toEqual(["edit from the browser"]));
    await waitFor(() => expect(screen.queryByText(/\d+ pending/)).toBeNull()); // the badge, not the prose note
  });

  it("says so when the project has no editable string attributes", async () => {
    render(EditPanel, { props: { facade: asFacade(new FakeFacade({ elements: [] })) } });
    await waitFor(() => expect(screen.getByText(/no editable string attributes/i)).toBeDefined());
  });
});
