I # CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project

zoxweb-core is an enterprise Java utility library (Maven artifact `org.zoxweb:zoxweb-core`, published to Maven Central) by XlogistX. Single Maven module, ~670 classes, compiled to **Java 8** (`jdk.version=1.8` in the pom) even though the local JDK is newer — do not use post-Java-8 language features or APIs in `src/main`.

## Build and test commands

```
mvn compile                            # compile
mvn package                            # jar + sources + javadoc (gpg sign runs at verify)
mvn test -DskipTests=false             # run tests — REQUIRED flag, see below
mvn test -DskipTests=false -Dtest=AddressInfoTest             # single test class
mvn test -DskipTests=false -Dtest=AddressInfoTest#methodName  # single test method
```

**Tests are skipped by default**: the pom sets `<skipTests>true</skipTests>` as a property. `mvn test` alone does nothing; always pass `-DskipTests=false`.

**Run Java through IntelliJ, not the shell.** Whenever you need to compile, run, or test Java code (a test class, a main, a scratch snippet), use the IntelliJ MCP tools (`mcp__idea__build_project`, `mcp__idea__execute_run_configuration`, `mcp__idea__execute_terminal_command`) rather than `mvn`/`java` from the Bash or PowerShell tool. IntelliJ is much faster (incremental build, warm JVM) and picks up every jar dependency from the Maven model automatically; shell runs must rebuild the classpath and are also intercepted by Avast on this machine.

Other build quirks:
- `src/main/java` is also declared as a resource directory, so non-`.java` files there (e.g. `org/zoxweb/conf/*.json`) ship inside the jar.
- The `maven-gpg-plugin` signs at the `verify` phase; `mvn install`/`mvn verify` will fail without the GPG key. Use `mvn package`/`mvn test` for normal development.
- Tests are JUnit 5 (Jupiter). A minority of older files still use JUnit 4-style imports.

## Architecture

### The `shared` vs `server` split (the one rule that governs the whole tree)

- `org.zoxweb.shared.*` — GWT/client-safe code: no threads, no `java.io.File`, no sockets, no `javax.net.ssl`, no JVM-only APIs. This is a design discipline (there is no `.gwt.xml` in this repo), but it must be preserved: **never add a server-only import to `shared`**.
- `org.zoxweb.server.*` — full-JVM code: NIO, TLS, crypto providers, thread pools, file I/O, HTTP execution.

### The NVEntity meta-model (the spine of everything)

Nearly every data object — DAOs, security identities, HTTP message configs, API configs — is an `NVEntity` (`org.zoxweb.shared.util`). An entity holds its state in a `Map<String, NVBase<?>>` and declares its schema statically:

- a nested `enum Param implements GetNVConfig` builds one `NVConfig` per field via `NVConfigManager.createNVConfig(...)`;
- a `public static final NVConfigEntity NVC_<NAME>` aggregates them (parent's `NVC_*` passed in for meta-inheritance);
- the constructor calls `super(NVC_<NAME>)`.

That schema drives JSON round-tripping (`GSONUtil.toJSON/fromJSON`, meta-aware) and persistence (`APIDataStore.search/insert/update` take an `NVConfigEntity` as the collection schema). Follow this idiom exactly when adding entity fields.

### Persistence contract, not implementation

`org.zoxweb.shared.api.APIDataStore` defines the datastore contract (CRUD, meta-driven search, sequences, dynamic enum maps). The only implementation in this repo is `org.zoxweb.server.util.MockAPIDataStore` (in-memory, for tests). Real database-backed implementations live in sibling repos — and they implement real `beginTransaction`/`abortTransaction`; the no-op defaults in the interface are fallbacks only. Don't flag transactional delete-then-insert patterns as unsafe on the grounds of the no-op defaults.

### NIO / TLS stack (`org.zoxweb.server.net`, `.net.ssl`)

- `NIOSocket` is the selector-loop engine: one instance handles server sockets, client sockets, and datagrams. Protocols plug in by subclassing `ProtocolFactoryBase` (mints per-connection `ProtocolHandler` instances) and registering via `NIOSocket.addServerSocket(port, backlog, factory)`. Reference implementation: `net/protocols/EchoProtocol`.
- TLS lives in `net.ssl`: `SSLNIOSocketHandlerFactory` + `SSLNIOSocketHandler` drive a non-blocking `SSLEngine` via an explicit state machine (`SSLStateMachine`, `SSLHandshakingState`, `SSLDataReadyState`).
- Layering is strict: `NIOSocket` = pure transport, the SSL layer = pure crypto, session callbacks (`BaseSessionCallback` and friends) = protocol logic. One `NIOSocket` + one thread pool drives HTTPS serving, tunnels, proxies, and client TLS simultaneously.
- The idle circuit breaker is `IOTimeout` (`server.net`): it watches a set of `UsageTracker`s and closes all of them once none was used for a full period; closing it cancels its timer. `ProtocolHandler` creates one on itself when built with a timeout (default 2.5 min) and closes it in its own `close()`; reads and writes both refresh the handler's usage.
- Tunnels live in `net.tunnel`: an incoming connection is a `TunnelPlainHandler`/`TunnelSSLHandler` (subclasses of `NIOSocketHandler`/`SSLNIOSocketHandler`); when it is established (plain: accept; TLS: handshake done) its `TunnelInterceptor` either returns a `TunnelSession` created on it or `null` for regular processing by the connection's normal callback. `TunnelFactory` is one user of that: fixed remote for every connection, or a caller-supplied interceptor. `TunnelSession` is a session callback (not a `ProtocolHandler`) that implements `SKHandler` and becomes the attachment of both selection keys: its `accept(SelectionKey)` receives the read events of both connections and tells them apart by the key. It reads the server connection itself (read loop for plain, the driver's `publish` call for TLS); the remote connection is a `TCPSessionCallback` inside the session, connected through `NIOSocket.addClientSocket(remote, timeout, true)` (synchronous connect; a TLS remote finishes its handshake over read events). Server bytes that arrive before the remote is ready are held in a `UByteArrayOutputStream` and written first when it is. Each side is plain or TLS independently; the session does all teardown. The older single-mode relays (`NIOTunnel`, the `TunnelCallback` built into `SSLNIOSocketHandler`, `ChannelRelayTunnel`) remain.
- **Before reviewing, explaining, or touching the `SSLEngine` driver (`SSLUtil`, `SSLSessionConfig`, the `SSL*StateMachine`s), read `META-SSL-ENGINE-DESIGN.md` (repo root) — mandatory and authoritative.** It documents the `publish`-is-the-loop model, the three-buffer contract, the five handlers, the FINISHED→NOT_HANDSHAKING drain chain, and §9: the list of wrong conclusions this code keeps attracting (`BUFFER_OVERFLOW` reachable, `_needUnwrap` "dropping" app data, the selector being blocked, `smartWrite` "spinning"). Do not re-derive them.
- **The SSL/TLS code paths are tuned and fragile. Do not refactor or "fix" them unprompted** — flag suspected issues and wait for an explicit ask. The handshake is serialized per session on one worker by design; `_needTask` does not block the selector.

### Meta protocol validators (`org.zoxweb.server.net.protocols`)

**Before touching this package, read `META-PROTOCOL.md` (repo root) — it is the single
authoritative document for the subsystem**: purpose and scope, the JSON schema, the engine, the
runtime flows (plain / immediate TLS / STARTTLS / UDP), buffer ownership, and the results
contract.

One-paragraph orientation: the package is a **JSON meta-driven service-conformance checker** —
the client side of uptime monitoring, deployment smoke tests, and TLS-posture/protocol regression
checks against endpoints the operator runs or is authorized to query. A session opens **one**
connection to **one** caller-supplied address, runs a short scripted request/response dialogue,
records a pass/fail verdict, and closes; there is no host discovery, no port ranging, and the
script deliberately cannot branch or compute. **Protocols live in JSON definition files, never in
code** (`src/test/resources/protocols/*.json`: ssh-banner, smtp-starttls, dns-probe): a definition
compiles fail-fast into an `ExchangeScript` (framing + linear step pump + results), hosted by
`TCPMetaProtocol` (extends `TCPSessionCallback`; TLS via the `CustomSSLStateMachine` path — both
immediate mode and the scripted `start_tls` upgrade with the injection residue check) or
`UDPMetaProtocol` (extends `UDPSessionCallback`, connected datagram channel). The caller hands
endpoint + validator to `NIOSocket.addClientSocket` / `addDatagramSocket` (or uses the
`ProtoConnect` factories/CLI), waits via `waitForClose`, and reads the verdict from
`getResults()` + `getCloseCause()` — the validator performs and closes the entire session itself.
(The former FSM-based `net.common.sm` package was deleted 2026-08-24 as too complicated; the
`org.zoxweb.server.fsm` engine itself remains.)

### Threading (`org.zoxweb.server.task`)

`TaskUtil` is the app-wide facade: `TaskUtil.defaultTaskProcessor()` / default task scheduler back everything (NIO, HTTP, timers). The pool is bounded (16–128 workers, ~1500–2000 deep queue with hysteresis backpressure at the dispatch layer). Configuration setters only work before first initialization.

Design philosophy (confirmed by the maintainer — check before flagging "defects"):
1. **The app must survive**: workers catch `Throwable` to stay alive; this is intentional, not sloppy error handling.
2. **No babysitting callers**: no hung-task protection or per-caller timeouts; callers are responsible for their own behavior.

### Security (`org.zoxweb.shared.security` + `org.zoxweb.server.security`)

Identity model: `PrincipalIdentifier` (login handle — username/email) resolves to a `SubjectIdentifier` (the subject, keyed by GUID). Linkage is by `subject_guid` across principals, credentials (`CredentialInfo`/`CIPassword`), and RBAC grants (`PermissionGrant`, `RoleGrant`, `RoleGroupGrant` referencing `PermissionInfo`/`RoleInfo`/`RoleGroupInfo` catalogs). The `DomainSecurityManager` contract is implemented outside this repo, by io-xlogistx's `ShiroDSDomainSecurityManager` on any `APIDataStore` (the in-repo `DomainSecurityManagerDefault` and its test were deleted by the user on 2026-10-05); `SecUtil` is the crypto facade (password hashing, JWT). A subject's last `PrincipalIdentifier` can never be deleted. `AuthorizationInfoLookup<I, O>` (input type first since 2026-10-05; it extends `DataDecoder<I, O>` and its default `decode` calls `lookupAuthorizationInfo`) is the lookup hook a realm implements; its implementers are in io-xlogistx `shiro`.

### HTTP

`org.zoxweb.shared.http` holds protocol value objects (`HTTPMessageConfig`, headers, status codes, WebSocket frames); `org.zoxweb.server.http` executes them (`OkHTTPCall`/`HTTPCall` clients, `HTTPNIOSocket` server on the NIO stack, `HTTPAPIBuilder`/`HTTPAPIEndPoint` REST toolkit).

### Utility naming conventions

- `SUS` — the one static helper facade for `shared` (null/empty guards, NV/meta-model, enum, lookup, string, token, hex and UTF-8 helpers). The former `SharedUtil` and `SharedStringUtil` were merged into it and deleted; do not recreate them. `SharedBase64`, `SharedMetaUtil` — other stateless static helpers safe for `shared`.
- `SUS.isEmpty`, `SUS.checkIfNulls` — the terse guards used everywhere.
- `Const` — central constants/enums bag; `MetaToken` — well-known field names (`SUBJECT_GUID`, `GUID`, `NAME`) used in datastore queries.
- `GSONUtil` (server) — the JSON hub for both generic and NVEntity-aware serialization.

## Tests layout

Real tests live in `src/test/java/org/zoxweb/{shared,server}/...` mirroring main packages, named `*Test.java`. Loose classes directly under `src/test/java/org/zoxweb/` with informal names (`OddTest`, `LambdaTest`, `QuickLZTest`, ...) are scratch/experiment code, not the suite. Some `server/net`, `server/http`, and TLS tests open real sockets and are not hermetic; meta-model and security tests use `MockAPIDataStore` and are self-contained.
