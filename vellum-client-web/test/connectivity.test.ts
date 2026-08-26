import { describe, expect, it, vi } from "vitest";
import {
  ConnectivityMonitor,
  bindNavigatorConnectivity,
  readinessProbe,
  type ConnectivityEnvironment,
} from "../src/net/connectivity.js";
import { NetworkError, AuthError } from "../src/errors.js";

describe("ConnectivityMonitor", () => {
  it("defaults to online and honors an initial state", () => {
    expect(new ConnectivityMonitor().state()).toBe("online");
    expect(new ConnectivityMonitor({ initial: "offline" }).isOffline()).toBe(true);
  });

  it("reports reachable/unreachable and fires listeners only on a change", () => {
    const m = new ConnectivityMonitor();
    const seen: string[] = [];
    m.subscribe((s) => seen.push(s));

    m.reportReachable(); // already online — no fire
    m.reportUnreachable();
    m.reportUnreachable(); // no change — no fire
    m.reportReachable();
    expect(seen).toEqual(["offline", "online"]);
    expect(m.isOnline()).toBe(true);
  });

  it("classifies a failure: NetworkError is unreachable, a domain error is reachable", () => {
    const m = new ConnectivityMonitor();
    m.reportFailure(new NetworkError("down", 0));
    expect(m.state()).toBe("offline");
    m.reportFailure(new AuthError("bad creds", 401)); // server answered
    expect(m.state()).toBe("online");
  });

  it("checkNow marks checking, then settles by the probe result", async () => {
    const m = new ConnectivityMonitor({ initial: "offline" });
    const seen: string[] = [];
    m.subscribe((s) => seen.push(s));

    expect(await m.checkNow(async () => true)).toBe("online");
    expect(seen).toEqual(["checking", "online"]);

    expect(await m.checkNow(async () => false)).toBe("offline");
    expect(await m.checkNow(async () => Promise.reject(new Error("boom")))).toBe("offline"); // a thrown probe → offline
  });

  it("observe reports reachable on success and classifies a rejection, rethrowing it", async () => {
    const m = new ConnectivityMonitor({ initial: "offline" });
    expect(await m.observe(Promise.resolve(42))).toBe(42);
    expect(m.isOnline()).toBe(true);

    await expect(m.observe(Promise.reject(new NetworkError("down", 0)))).rejects.toBeInstanceOf(NetworkError);
    expect(m.isOffline()).toBe(true);
  });

  it("unsubscribe stops a listener, and a throwing listener cannot break the monitor", () => {
    const m = new ConnectivityMonitor();
    const good = vi.fn();
    m.subscribe(() => {
      throw new Error("bad listener");
    });
    const off = m.subscribe(good);
    m.reportUnreachable();
    expect(good).toHaveBeenCalledWith("offline");
    off();
    m.reportReachable();
    expect(good).toHaveBeenCalledTimes(1); // unsubscribed
  });

  it("readinessProbe maps readyz to a boolean and swallows a thrown probe", async () => {
    expect(await readinessProbe({ readyz: async () => ({ ready: true }) })()).toBe(true);
    expect(await readinessProbe({ readyz: async () => ({ ready: false }) })()).toBe(false);
    expect(await readinessProbe({ readyz: async () => Promise.reject(new Error("x")) })()).toBe(false);
  });
});

/** A minimal EventTarget stand-in for the navigator binding test. */
class FakeTarget {
  private readonly handlers = new Map<string, Set<() => void>>();
  addEventListener(type: string, listener: () => void): void {
    (this.handlers.get(type) ?? this.handlers.set(type, new Set()).get(type)!).add(listener);
  }
  removeEventListener(type: string, listener: () => void): void {
    this.handlers.get(type)?.delete(listener);
  }
  fire(type: string): void {
    for (const h of this.handlers.get(type) ?? []) h();
  }
  count(type: string): number {
    return this.handlers.get(type)?.size ?? 0;
  }
}

describe("bindNavigatorConnectivity", () => {
  const envWith = (target: FakeTarget, onLine?: boolean): ConnectivityEnvironment => ({
    target,
    navigator: onLine === undefined ? {} : { onLine },
  });

  it("seeds from navigator.onLine and maps online/offline events", async () => {
    const target = new FakeTarget();
    const m = new ConnectivityMonitor();
    bindNavigatorConnectivity(m, undefined, envWith(target, false));
    expect(m.isOffline()).toBe(true); // seeded offline

    target.fire("online"); // no probe → reports reachable directly
    expect(m.isOnline()).toBe(true);
    target.fire("offline");
    expect(m.isOffline()).toBe(true);
  });

  it("an online event runs the readiness probe rather than blindly asserting online", async () => {
    const target = new FakeTarget();
    const m = new ConnectivityMonitor({ initial: "offline" });
    const probe = vi.fn(async () => false); // network is up, but the Vellum server is not reachable yet
    bindNavigatorConnectivity(m, probe, envWith(target));

    target.fire("online");
    await Promise.resolve(); // let checkNow settle
    await Promise.resolve();
    expect(probe).toHaveBeenCalled();
    expect(m.isOffline()).toBe(true); // stayed offline because the probe said not-ready
  });

  it("returns an unsubscribe that detaches both listeners", () => {
    const target = new FakeTarget();
    const off = bindNavigatorConnectivity(new ConnectivityMonitor(), undefined, envWith(target));
    expect(target.count("online") + target.count("offline")).toBe(2);
    off();
    expect(target.count("online") + target.count("offline")).toBe(0);
  });
});
