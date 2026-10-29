/**
 * Reads a cross-origin response's headers from a real browser, which is the only thing that can say whether
 * `Access-Control-Expose-Headers` is honoured.
 *
 * Every other browser tier here is deliberately *same-origin*: the harness proxy serves the page and reverse-
 * proxies the API, so the browser applies no CORS at all and can read every header. That is what makes those
 * tiers quiet about this, and why this one goes straight at `serverUrl` instead.
 */
(window as unknown as { corsProbe: (serverUrl: string) => Promise<unknown> }).corsProbe = async (
  serverUrl: string,
) => {
  // A custom request header forces a real preflight, so the OPTIONS round trip is part of what this proves:
  // without `X-Correlation-Id` in Access-Control-Allow-Headers the browser never sends the GET at all.
  const res = await fetch(serverUrl + "/metrics", {
    headers: { "X-Correlation-Id": "cors-probe-id" },
  });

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
  };
};
