# Chat Flow architecture

## Overview

```
Browser (HTML/CSS/JS, Bootstrap 5)                         Spring Boot 3.5 (Java 21 bytecode, embedded Tomcat)
┌─────────────────────────────┐   HTTPS/JSON   ┌───────────────────────────────────────────────────────────┐
│ api.js  fetch + CSRF header │ ─────────────▶ │ Security filter chain (session, CSRF, CSP, authz)         │
│ ws.js   ChatSocket          │                │   ├─ Controllers (REST)  ─▶ Services ─▶ Repositories (JPA)│──▶ MySQL 8
│ chat.js / rooms.js / ...    │ ◀────────────▶ │   └─ /ws/chat handshake ─▶ AuthHandshakeInterceptor       │   (HikariCP)
└─────────────────────────────┘   WebSocket    │        ChatWebSocketHandler ─▶ WebSocketEventHandler      │
                                               │        ─▶ Services (persist, one tx) ── AFTER_COMMIT ──┐   │
                                               │        MessageRouter ◀─────── domain events ───────────┘   │
                                               │          └─▶ ws-fanout pool ─▶ WebSocketSessionManager    │
                                               │        PresenceManager · RoomSessionManager · Metrics     │
                                               │ LocalFileStorageService ─▶ ./data/uploads                 │
                                               └───────────────────────────────────────────────────────────┘
```

The frontend is plain static files in `frontend/`. Maven copies them into the jar as `static/`, so a single process serves both the UI and the API from one origin. That keeps cookies same-site and the CSP strict.

## Backend packages (`com.chatflow`)

| Package | Responsibility |
|---|---|
| `config` | `SecurityConfig` (filter chain, CSRF, sessions, headers), `WebSocketConfig` (endpoint and origins), `ExecutorConfig` (fan-out pool), `ChatFlowProperties`, `StartupTasks` (admin bootstrap, audit cleanup) |
| `security` | `ChatUserPrincipal` (identity in the session, credentials erased), `ChatUserDetailsService`, `SpaCsrfTokenRequestHandler`, JSON 401/403 handlers |
| `controller` | REST endpoints. They only translate HTTP to and from service calls; no logic lives here |
| `service` | business rules and authorization: Auth, User, Conversation, Room, Message, Receipt, Attachment, Admin, Metrics, Storage |
| `repository` | Spring Data JPA interfaces with explicit JPQL for every hot query |
| `entity` | JPA model, see `docs/database-design.md` |
| `dto` | Java records for requests and responses, with Bean Validation annotations |
| `websocket` | the real-time engine (below) |
| `exception` | `ApiException` and `GlobalExceptionHandler`, which produce one JSON envelope and never leak stack traces |
| `util` | token bucket, fixed-window limiter, latency recorder, file-type detection, text sanitizing |

## WebSocket engine

| Component | Role |
|---|---|
| `AuthHandshakeInterceptor` | Rejects the upgrade (401) unless the HTTP session holds an authenticated `ChatUserPrincipal`; stores the user id taken from that principal on the socket |
| `ChatWebSocketHandler` | Connection lifecycle: wraps each session in `ConcurrentWebSocketSessionDecorator` (thread-safe sends, 512 KB buffer, 10 s send limit, slow consumers terminated); applies frame limits; parses strictly; rate-limits; dispatches; cleans up exactly once; runs the stale-connection sweep |
| `WebSocketEventHandler` | Executes each event type, re-checking authorization every time |
| `WebSocketSessionManager` | `ConcurrentHashMap<sessionId, conn>` and `ConcurrentHashMap<userId, Set<conn>>`. `compute()` makes "first connection" and "last connection" decisions atomic. Rejects duplicate registration and enforces a per-user connection limit. Closes sockets on logout or session expiry (`HttpSessionDestroyedEvent`), account disablement, and graceful shutdown (`SmartLifecycle`, 1001) |
| `RoomSessionManager` | Room membership snapshots for fan-out and authorization. Lock-free reads; versioned invalidation after commit, so a stale load cannot overwrite a newer change |
| `PresenceManager` | Online/offline derived from connections; persists last-seen |
| `MessageRouter` | Computes recipients on the server and fans out on the bounded pool, after commit |
| `WsPayloads` | Serializes each frame once; the same `TextMessage` goes to every recipient |
| `ReceiptAggregator` (service) | Single-threaded, coalescing recomputation of group-message DELIVERED/READ aggregates after receipts commit. It replaced per-acknowledgement row locks, which exhausted the DB pool under load (see `performance-report.md`) |

### Thread model

1. **Tomcat NIO worker threads** (max 200) read frames. Frames from one connection arrive in order. Validation and persistence (one short transaction) run here.
2. After commit, `@TransactionalEventListener(AFTER_COMMIT)` hands delivery to **`ws-fanout`**, a `ThreadPoolTaskExecutor` with 8 core threads, 32 max and a queue of 20,000. Its rejection policy is `CallerRunsPolicy`, which works as back-pressure. There is no thread per message.
3. Presence notifications, offline replay and audit writes also run on `ws-fanout`.
4. `@Scheduled` threads handle the stale-connection sweep (every 30 s) and rate-limiter cleanup.

Sends go through `ConcurrentWebSocketSessionDecorator`. If another thread is already writing to the same socket, the frame is buffered instead of blocking the fan-out thread. A client whose buffer exceeds 512 KB, or that cannot drain within 10 s, is disconnected so it cannot stall the server.

## Request flow: sending a message

1. The browser renders an optimistic bubble (clock icon) and sends `CHAT_MESSAGE` with a fresh UUID `clientMessageId`. The frame is kept in the client outbox.
2. The handler checks the size limit, takes a rate-limit token, parses strictly, authorizes the sender (participant or member caches), and checks the idempotency key.
3. `MessageService` runs one transaction: INSERT the message, UPDATE `last_message_at`, advance the sender's read pointer, publish `MessageCreated`. Then commit.
4. The handler sends `MESSAGE_ACK` (SENT) to the sending socket, and the client replaces the clock with ✓. `MessageRouter` fans `CHAT_MESSAGE` out to every participant's connection, the sender's other tabs included.
5. Recipient clients send `MESSAGE_DELIVERED` (batched every 150 ms). The sender sees ✓✓. When the chat is visible they send `MESSAGE_READ`, and the sender sees blue ✓✓.

## Security model

- **Authentication**: BCrypt (cost 10), with session fixation protection by changing the session id on login. Sessions are registered in a `SessionRegistry`, so an admin can revoke them. The session cookie is `HttpOnly`, `SameSite=Lax`, and `Secure` when `COOKIE_SECURE=true`. The idle timeout is 30 minutes; open tabs keep the session alive only while the user is active.
- **CSRF**: the token lives in the `XSRF-TOKEN` cookie and is sent back in the `X-XSRF-TOKEN` header. It is required for every unsafe method, login and logout included, and is rotated on login. The WebSocket handshake (a GET) is protected by the `Origin` allow-list plus the SameSite cookie.
- **Authorization**: every service method checks membership or ownership using the server-side user id. Inaccessible private resources return 404 rather than 403, so their ids cannot be probed. Admin routes require `ROLE_ADMIN`.
- **Input**: Bean Validation on DTOs, strict WebSocket parsing (unknown fields rejected), control-character stripping, length limits, escaped LIKE patterns, and JPA parameter binding (no SQL injection).
- **XSS**: the UI builds every node with `textContent` and never uses `innerHTML` with user data. The CSP is strict: `script-src 'self' cdn.jsdelivr.net`, no inline script. `X-Frame-Options: DENY` and `nosniff` are set.
- **Uploads**: 10 MB limit; the type comes from magic bytes and must be on an allow-list (PNG, JPEG, GIF, WebP, PDF, OOXML with its internal structure verified, legacy Office, plain text, ZIP); SVG, HTML and executables are rejected. Files are stored under random UUID names inside a confined directory, served with a sandbox CSP and `nosniff`, and only raster images may display inline. Downloads require access to a message that carries the file.
- **Abuse control**: login is limited to 10 attempts per 5 minutes per IP and username; registration to 20 per hour per IP; WebSocket frames by token buckets; connections to 10 per user.

## Scaling beyond one node (future)

Presence, room snapshots and socket registries are in-memory, so the application runs as a single node today. To scale horizontally: move HTTP sessions to Spring Session (Redis), publish `MessageCreated` and the other events through Redis pub/sub so each node delivers to its local sockets, use sticky load balancing or a shared presence store, and put Nginx in front for TLS and WebSocket proxying.
