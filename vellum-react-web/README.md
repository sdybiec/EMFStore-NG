# @vellum/react

Thin **React bindings** for the Vellum browser client (ADR 0015 phase 4) — hooks over the framework-neutral
[`@vellum/client`](../vellum-client-web). The client holds all the logic; these are just the React lifecycle glue
(context + `useEffect`/`useState`), mirroring the RCP "headless kit + thin UI" split.

## Install

```bash
npm install @vellum/react @vellum/client react
```

`react` is a peer dependency (18 or 19); `@vellum/client` is the core. For the full API surface, see the
[Web SDK reference](../docs/vellum-web-sdk-reference.md).

## Usage

```tsx
import { VellumClient } from "@vellum/client";
import { VellumProvider, useProjects, useVersionEvents, usePresence } from "@vellum/react";

const client = VellumClient.open("https://vellum.example");

function App() {
  return (
    <VellumProvider client={client}>
      <Workspace projectId="my-project" />
    </VellumProvider>
  );
}

function Workspace({ projectId }: { projectId: string }) {
  const { projects, loading, reload } = useProjects();

  // Auto-update: a remote commit re-lists (or, with the engine, runs update()).
  useVersionEvents(projectId, () => reload());

  // "Also here": who else is editing.
  const { peers, announce, status } = usePresence(projectId);

  if (loading) return <p>Loading…</p>;
  return (
    <>
      <ul>{projects.map((id) => <li key={id}>{id}</li>)}</ul>
      <p>{peers.length} also here · {status}</p>
    </>
  );
}
```

## Hooks

| Hook | Wraps | Returns |
| --- | --- | --- |
| `useVellumClient()` | the provided client | the `VellumClient` (throws outside a `<VellumProvider>`) |
| `useProjects()` | `client.projects.listProjects` | `{ projects, loading, error, reload }` |
| `useVersionEvents(projectId, onEvent?)` | `VersionEventStream` | `{ event, status }` — the auto-update trigger |
| `usePresence(projectId)` | `PresenceSession` | `{ peers, announce, status }` — the "also here" list |

Each realtime hook opens its ticket-reconnecting stream on mount and closes it on unmount or when `projectId` changes;
a null `projectId` subscribes to nothing. Everything reactive comes from the client's own callbacks, so there is no
polling.

## Development

```bash
npm install       # symlinks ../vellum-client-web via the file: dependency (build it first)
npm run typecheck # tsc --noEmit (strict, react-jsx)
npm test          # vitest (jsdom) + @testing-library/react
npm run build     # emit dist/ (ESM + .d.ts)
```

The tests render each hook with `@testing-library/react` under jsdom, driving fake `EventSource`/`WebSocket` and a
scripted `fetch` through the client — no live server or browser needed.
