import { vitePreprocess } from "@sveltejs/vite-plugin-svelte";

/** Lets `<script lang="ts">` blocks in the components be TypeScript. */
export default { preprocess: vitePreprocess() };
