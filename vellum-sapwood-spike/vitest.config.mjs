import { fileURLToPath } from "node:url";
import { defineConfig } from "vitest/config";

// Sapwood comes from npm (@emf-sapwood/core and @emf-sapwood/xmi, pinned in package.json); until 0.1.0 was published it
// was reached by path into a sibling checkout, which this file used to require.
//
// ONE copy of Sapwood. These tests import the binding's sources from ../vellum-sapwood-web/src, and those resolve
// @emf-sapwood/* from that package's node_modules while the tests resolve it from this one's: two copies of the core,
// so an object made by one is not an EObject to the other, and every recorder call failed with "eContents is not a
// function". Both resolve to the binding's copy, which is the one an app would load.
const binding = (pkg) => fileURLToPath(new URL(`../vellum-sapwood-web/node_modules/@emf-sapwood/${pkg}`, import.meta.url));
export default defineConfig({
  resolve: { alias: { "@emf-sapwood/core": binding("core"), "@emf-sapwood/xmi": binding("xmi") } },
});
