/**
 * The wire-protocol version this client speaks. A browser client updates independently of the server, so publish this
 * against a server protocol version and bump it on any breaking wire change.
 *
 * <p>A dedicated negotiation endpoint is a follow-on; today the client declares its version here and relies on the
 * server's additive-JSON discipline (unknown fields ignored) for forward compatibility. It is intentionally NOT sent
 * as a custom request header — an unlisted header would fail the CORS preflight (ADR 0015 phase 0.1 allowlist).
 */
export const PROTOCOL_VERSION = "1";
