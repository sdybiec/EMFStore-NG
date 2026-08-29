import { VellumTransport, RepositoryEndpoint, HistoryGateway } from "../dist/index.js";

/** Drives the HistoryGateway tag verbs against the live server, from a real browser. */
(window as unknown as { tagsProbe: (o: string) => Promise<unknown> }).tagsProbe = async (origin: string) => {
  const login = await fetch(origin + "/login", {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ username: "e2e", password: "e2epass" }),
  });
  const { sessionId } = await login.json();
  const t = new VellumTransport({ baseUrl: origin });
  t.setSession(sessionId);
  const endpoint = new RepositoryEndpoint(t);
  const history = new HistoryGateway(t);

  const P = "tag-probe";
  const base = { elements: [{ id: "b", type: "B", attributes: {}, references: {}, maps: {}, featureMaps: {}, multiAttributes: {} }] };
  const shared = await endpoint.share(P, base, { author: "e2e", timestamp: null, message: "init" });
  const head = shared.version;

  const empty = await history.tags(P);
  await history.tag(P, head, "v2.0");
  const afterTag = await history.tags(P);
  const rows = await history.history(P, "trunk");
  const rowTags = rows.find((r) => r.id === head)?.tags ?? [];

  const oddName = "release/2.0 final&x=1";
  await history.tag(P, head, oddName);
  const afterOdd = await history.tags(P);

  const removedExisting = await history.removeTag(P, "v2.0");
  const removedAbsent = await history.removeTag(P, "never-attached");
  const afterRemove = await history.tags(P);

  return { head, empty, afterTag, rowTags, oddName, afterOdd, removedExisting, removedAbsent, afterRemove };
};
