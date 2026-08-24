import net from "node:net";
import { describe, expect, it } from "vitest";
import { freeLoopbackPort } from "../src/port.js";

describe("freeLoopbackPort", () => {
  it("returns a port that is actually bindable on loopback", async () => {
    const port = await freeLoopbackPort();
    expect(port).toBeGreaterThan(0);
    expect(port).toBeLessThan(65536);

    // The returned port is released, so a server can bind it.
    await new Promise<void>((resolve, reject) => {
      const server = net.createServer();
      server.once("error", reject);
      server.listen(port, "127.0.0.1", () => server.close(() => resolve()));
    });
  });
});
