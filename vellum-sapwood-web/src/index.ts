// @vellum/sapwood: a Sapwood live model synced through a Vellum workspace (ADR 0022). Unpublished; see README.md.
export { SapwoodBinding, type BindableWorkspace, type SyncResult } from "./binding.js";
export { VellumRecorder } from "./recorder.js";
export { writeBack, writeBackChanges, differsFrom, type Changes, type WriteBackReport } from "./writeback.js";
export { projectOf, elementOf, subtreeOf, idOf, type WireElement } from "./model.js";
