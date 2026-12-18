/**
 * Resolving conflicts element by element (`resolveKeepingTheirs`), on the real engine: the browser's counterpart of
 * the desktop's `EmfWorkspaceProject.resolveKeepingTheirs`, which Bindery's browser Vellum engine resolves through.
 */
import { beforeAll, describe, expect, it } from "vitest";
import type { EObject, EPackage } from "@emf-sapwood/core";
import { find, librarian, metamodel, seedProject, server } from "./support.js";

let pkg: EPackage;
beforeAll(async () => {
  pkg = await metamodel();
});

const title = (o: EObject) => o.eGet(o.eClass().getEStructuralFeature("title")!);
const retitle = (o: EObject, value: string) => o.eSet(o.eClass().getEStructuralFeature("title")!, value);

describe("resolveKeepingTheirs", () => {
  it("keeps the server's side for the elements named and the local side for the rest", async () => {
    const backend = server(seedProject(pkg));
    const ana = await librarian(pkg, backend);
    const bob = await librarian(pkg, backend);
    retitle(find(ana.binding, "i0"), "Ana's i0");
    retitle(find(ana.binding, "i1"), "Ana's i1");
    expect((await ana.binding.sync("Ana's titles")).commit).toBe("COMMITTED");

    retitle(find(bob.binding, "i0"), "Bob's i0");
    retitle(find(bob.binding, "i1"), "Bob's i1");
    expect(await bob.binding.update("AbortOnHardConflict")).toBe("ABORTED");
    expect(await bob.ws.facade.conflicts()).toHaveLength(2);

    const out = await bob.ws.facade.resolveKeepingTheirs(["i0"]);
    expect(out.status).toBe("MERGED");
    expect(await bob.ws.facade.conflicts()).toEqual([]);
    await bob.binding.reload();
    expect(title(find(bob.binding, "i0"))).toBe("Ana's i0");
    expect(title(find(bob.binding, "i1"))).toBe("Bob's i1");

    expect(await bob.binding.commit("Bob keeps his i1")).toBe("COMMITTED");
    const ana2 = await librarian(pkg, backend);
    expect(title(find(ana2.binding, "i0"))).toBe("Ana's i0");
    expect(title(find(ana2.binding, "i1"))).toBe("Bob's i1");
  });

  it("is UP_TO_DATE when nothing is waiting to be resolved", async () => {
    const backend = server(seedProject(pkg));
    const ana = await librarian(pkg, backend);
    expect((await ana.ws.facade.resolveKeepingTheirs(["i0"])).status).toBe("UP_TO_DATE");
  });
});
