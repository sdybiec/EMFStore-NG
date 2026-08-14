# Vellum standalone server distribution

A self-contained, runnable Vellum server. Everything it needs is under `lib/`, including the embedded **Jetty 12**
jars — so the default HTTP host (`vellum.http.provider=auto`) resolves to **Jetty**: HTTP/2, real per-request
timeouts, and WebSocket presence.

## Run

```sh
bin/vellum-server            # Linux / macOS
bin\vellum-server.bat        # Windows
```

The server prints a startup banner with the repository and admin ports, then serves until `Ctrl-C`.

## Configure

Everything is set through `VELLUM_*` environment variables (see `docs/config-reference.md` in the source tree for the
full list). Common ones:

| Variable | Meaning | Default |
| --- | --- | --- |
| `VELLUM_REPOSITORY_PORT` | client-facing repository port (`0` = ephemeral) | `8080` |
| `VELLUM_ADMIN_PORT` | operator admin port (`0` = ephemeral) | `8081` |
| `VELLUM_HTTP_PROVIDER` | `auto` (default → Jetty here), `jetty`, or `jdk` | `auto` |
| `VELLUM_DB_URL` | JDBC URL for a fleet node (e.g. `jdbc:h2:file:./vellum`); unset ⇒ in-memory | — |
| `VELLUM_USERS` | `user:password[,user:password]` for the memory auth provider | `admin:admin` |
| `VELLUM_PRESENCE_ENABLED` | opt in to the WebSocket presence channel (Jetty only) | `false` |

Extra JVM flags go in `JAVA_OPTS` (e.g. `JAVA_OPTS=-Xmx1g`).

## Logging

The server logs through SLF4J but ships **no binding** (it runs against the NOP provider, so logs are silent by
default — matching the rest of the project). To capture logs, drop a binding jar into `lib/` — e.g.
`slf4j-simple-<version>.jar` (stderr) or a Logback setup — and it is picked up automatically on the next start.

## Which distribution is this?

This is the **standalone** server — it ships Jetty and defaults to it. It is distinct from the lean, Jetty-less
bundle the Vellum workbench embeds for its single-user **Local Vellum** (which pins `vellum.http.provider=jdk` for a
fast, small footprint). Both run the same `ServerLauncher`; they differ only in what is on the classpath and which
host the default resolves to.
