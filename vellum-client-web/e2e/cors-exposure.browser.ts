/**
 * Reads a cross-origin response's headers from a real browser, which is the only thing that can say whether
 * `Access-Control-Expose-Headers` is honoured.
 *
 * Every other browser tier here is deliberately *same-origin*: the harness proxy serves the page and reverse-
 * proxies the API, so the browser applies no CORS at all and can read every header. That is what makes those
 * tiers quiet about this, and why this one goes straight at `serverUrl` instead.
 */
(window as unknown as { corsProbe: (serverUrl: string, adminUrl: string) => Promise<unknown> }).corsProbe =
  async (serverUrl: string, adminUrl: string) => {
  // A custom request header forces a real preflight, so the OPTIONS round trip is part of what this proves:
  // without `X-Correlation-Id` in Access-Control-Allow-Headers the browser never sends the GET at all.
  const res = await fetch(serverUrl + "/metrics", { headers: { "X-Correlation-Id": "cors-probe-id" } }).catch(
    // Symmetric with the admin branch below: a refused preflight is a reading, and letting it propagate
    // replaces every check here with one stack trace.
    (e) => ({ status: 0, headers: { get: () => null }, text: async () => "", blocked: String(e) }) as Response,
  );

  return {
    status: res.status,
    // In the expose list, and now actually sent — a header the server advertised for months and never set.
    correlationId: res.headers.get("X-Correlation-Id"),
    // Sent on this very response (the CORS branch sets `Vary: Origin`) and deliberately NOT in the expose
    // list. The browser must hide it. This is the control: if it is readable, the browser is not enforcing the
    // list and the line above says nothing about exposure.
    vary: res.headers.get("Vary"),
    // CORS-safelisted, so readable with no expose entry at all. If this were null the fetch itself failed and
    // every other reading here is about a response that never arrived.
    contentType: res.headers.get("Content-Type"),
    // Proof the body crossed too, not just the status line.
    bodyStart: (await res.text()).slice(0, 24),
    // The operator port, which is a THIRD origin: the page is served by the proxy, the API is on the server's
    // own port, and this is on another again. It carries one expose entry where the repository port carries
    // six — `X-Correlation-Id`, the only response header it sends that a browser needs permission for — and
    // until the launcher was made to hand it the allowlist it granted no origin at all, so none of this was
    // reachable on a launched node.
    admin: await (async () => {
      try {
        const a = await fetch(adminUrl + "/admin/node", { headers: { "X-Correlation-Id": "cors-probe-admin" } });
        return {
          status: a.status,
          correlationId: a.headers.get("X-Correlation-Id"),
          // Sent by that port's CORS branch and absent from its one-entry expose list, so the browser must
          // hide it — the same control as above, on a port whose list is short enough that an over-broad one
          // would otherwise be invisible.
          vary: a.headers.get("Vary"),
          blocked: null,
        };
      } catch (e) {
        // **A refused preflight is a reading, not an error.** When the allowlist does not name this origin the
        // browser rejects the fetch outright, and letting that propagate crashed the whole tier with
        // `TypeError: Failed to fetch` and a stack — found by injecting exactly that regression, which is the
        // one this half of the tier exists to catch and the one whose diagnosis was therefore worst. Reported
        // as a status of 0 so the check below fails by name and says what the browser did.
        return { status: 0, correlationId: null, vary: null, blocked: String(e) };
      }
    })(),
  };
};
