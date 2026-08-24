import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { VellumClient } from "@vellum/client";
import { VellumProvider } from "@vellum/react";
import { App } from "../src/App";
import { LoginForm } from "../src/components/LoginForm";
import { ProjectList } from "../src/components/ProjectList";

const BASE = "https://vellum.example";

/** A scripted fetch answering the handful of endpoints the app touches. */
function scriptedFetch(): typeof fetch {
  return (async (input: string) => {
    const path = input.slice(BASE.length).split("?")[0];
    const body =
      path === "/login"
        ? { sessionId: "sess-1" }
        : path === "/projects"
          ? { projects: ["alpha", "beta"] }
          : {};
    return new Response(JSON.stringify(body), { status: 200, headers: { "Content-Type": "application/json" } });
  }) as unknown as typeof fetch;
}

function makeClient(): VellumClient {
  return VellumClient.open(BASE, { fetch: scriptedFetch() as never });
}

afterEach(() => cleanup());

describe("App", () => {
  it("shows the login screen before a client is connected", () => {
    render(<App />);
    expect(screen.getByRole("button", { name: /connect/i })).toBeDefined();
  });
});

describe("LoginForm", () => {
  it("logs in and hands the connected client up", async () => {
    const onConnected = vi.fn();
    render(<LoginForm onConnected={onConnected} connect={() => makeClient()} />);

    fireEvent.change(screen.getByLabelText(/username/i), { target: { value: "alice" } });
    fireEvent.change(screen.getByLabelText(/password/i), { target: { value: "pw" } });
    fireEvent.click(screen.getByRole("button", { name: /connect/i }));

    await waitFor(() => expect(onConnected).toHaveBeenCalledTimes(1));
    const client = onConnected.mock.calls[0]![0] as VellumClient;
    expect(client.session()).toBe("sess-1");
  });

  it("surfaces a login error without connecting", async () => {
    const onConnected = vi.fn();
    const failing = () =>
      VellumClient.open(BASE, {
        fetch: (async () =>
          new Response(JSON.stringify({ error: "bad credentials" }), { status: 401 })) as never,
      });
    render(<LoginForm onConnected={onConnected} connect={failing} />);
    fireEvent.click(screen.getByRole("button", { name: /connect/i }));
    await waitFor(() => expect(screen.getByRole("alert").textContent).toMatch(/bad credentials/));
    expect(onConnected).not.toHaveBeenCalled();
  });
});

describe("ProjectList", () => {
  it("renders the catalog and reports the selection", async () => {
    const onSelect = vi.fn();
    render(
      <VellumProvider client={makeClient()}>
        <ProjectList selected="alpha" onSelect={onSelect} />
      </VellumProvider>,
    );
    await waitFor(() => expect(screen.getByRole("button", { name: "beta" })).toBeDefined());
    const alpha = screen.getByRole("button", { name: "alpha" });
    expect(alpha.className).toContain("selected");
    fireEvent.click(screen.getByRole("button", { name: "beta" }));
    expect(onSelect).toHaveBeenCalledWith("beta");
  });
});
