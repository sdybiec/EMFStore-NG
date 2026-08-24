import net from "node:net";

/**
 * Allocate a free TCP port on the loopback interface. Binds an ephemeral listener to port 0, reads back the
 * OS-assigned port, and releases it — the sidecar then launches the server bound to that port. There is an
 * inherent TOCTOU window (the port is free when returned, could be taken before the server binds), but on a
 * single desktop that races nothing; the server's own bind failure is the backstop.
 */
export function freeLoopbackPort(): Promise<number> {
  return new Promise((resolve, reject) => {
    const srv = net.createServer();
    srv.once("error", reject);
    srv.listen(0, "127.0.0.1", () => {
      const address = srv.address();
      if (address && typeof address === "object") {
        const { port } = address;
        srv.close(() => resolve(port));
      } else {
        srv.close(() => reject(new Error("could not determine a free loopback port")));
      }
    });
  });
}
