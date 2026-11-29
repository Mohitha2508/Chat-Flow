# Chat Flow: Real-Time Communication and Messaging Platform

Chat Flow is a full-duplex, real-time messaging platform built with **Java 21 bytecode on Spring Boot 3.5**, **native WebSockets**, **MySQL 8** and a **Bootstrap 5 / vanilla JavaScript** frontend. It supports private chats, group rooms, presence, typing indicators, explicit delivery and read receipts, message editing and deletion, file sharing, search and an admin dashboard.

---

## 1. Introduction
Chat Flow is a single deployable Spring Boot application that serves a REST API, a WebSocket endpoint (`/ws/chat`) and the web UI from one origin. Messages are persisted in MySQL before they are broadcast. Delivery and read states come only from explicit client acknowledgements.

## 2. Problem statement
Teams need instant one-to-one and group communication with trustworthy state: who is online, whether a message actually reached the other person, and whether it was read. Messages must survive restarts, stay private to their participants, and be searchable. Many simple chat demos broadcast over a socket without persistence, authorization or acknowledgement semantics, so the "delivered" ticks they show cannot be relied on.

## 3. Objectives
1. Real-time private and group messaging over a single persistent WebSocket per tab.
2. Durable, paginated, searchable history in MySQL.
3. Secure, session-based authentication with CSRF protection and authorization in both REST and WebSocket paths.
4. Correct presence with multiple sessions per user, plus typing indicators.
5. An honest message lifecycle (SENT, DELIVERED, READ) with idempotent submission.
6. Safe file sharing, moderation and an admin dashboard.
7. A concurrency design tested at 100, 250 and 500 concurrent connections.

## 4. Proposed system
A modular monolith (`controller → service → repository`) plus a dedicated WebSocket engine. The flow for every message is **validate → authorize → persist in one short transaction → acknowledge → fan out after commit** on a bounded thread pool. See [docs/architecture.md](docs/architecture.md).

## 5. Features
| Area | Implemented |
|---|---|
| Authentication | registration, login with username or e-mail, logout, BCrypt, HTTP sessions, session fixation protection, 30-minute expiry, admin session revocation, profile, avatar upload, password change |
| Private messaging | user search, start conversation, instant send and receive, history with keyset pagination, unread counts, replies, edits (audited), soft deletes, sent/delivered/read ticks |
| Group rooms | create, public or private, description, join, leave, owner/admin/member roles, add or remove members, promote, transfer ownership, member list, room history, delete (owner or platform admin), isolated broadcasts |
| WebSocket engine | authenticated handshake, origin allow-list, strict typed protocol, rate limiting, 64 KB frame limit, heartbeats, stale-session sweep, reconnect with backoff, idempotent resend outbox, duplicate-session refusal, per-user connection cap, graceful shutdown |
| Receipts | explicit `MESSAGE_DELIVERED` and `MESSAGE_READ`, per-recipient receipts in MySQL, group aggregates, offline replay on reconnect, "message info" view |
| Presence | online/offline across tabs and devices (offline only when the last connection closes), last seen, active users list, join/leave notices, typing indicators |
| Message management | edit (sender only), delete (sender, room moderators, platform admin), reply, report, search with date range, date-filtered history |
| Files | multipart upload (10 MB), magic-byte type detection and allow-list, sanitized names, random storage names, image previews and lightbox, secure downloads, shared-media panel |
| Admin | totals, online users, open connections, messages per day, active rooms, reports queue (dismiss or delete), user enable/disable and role changes, live connections, CPU, heap, DB pool, latency percentiles |
| UI | landing, register, login, three-column chat dashboard, rooms, profile and admin pages; dark and light themes; responsive down to phone width |

## 6. Architecture
```
Browser ──HTTPS/JSON──▶ Spring Security (session, CSRF, CSP) ─▶ Controllers ─▶ Services ─▶ JPA ─▶ MySQL (HikariCP)
   │                                                                │
   └──WebSocket /ws/chat──▶ AuthHandshakeInterceptor ─▶ ChatWebSocketHandler ─▶ WebSocketEventHandler
                                                         │                     └▶ Services (one tx)
                                                         │                           │ AFTER_COMMIT event
                                     WebSocketSessionManager ◀── MessageRouter ◀─────┘ (ws-fanout pool)
                                     PresenceManager · RoomSessionManager · Metrics
```
Details: [docs/architecture.md](docs/architecture.md).

## 7. Technology stack
| Layer | Technology |
|---|---|
| Backend | Java (compiled with `--release 21`), Spring Boot 3.5.16, Spring Web, Spring WebSocket (native, no STOMP), Spring Security 6, Spring Data JPA / Hibernate 6.6, Bean Validation, Maven (wrapper included) |
| Database | MySQL 8.0, HikariCP |
| Frontend | HTML5, CSS3 (custom design system), vanilla JavaScript, Bootstrap 5.3, Bootstrap Icons, native `WebSocket` API |
| Testing | JUnit 5, Mockito, Spring Boot Test, H2 (MySQL mode) for the automated suite, JDK `java.net.http` WebSocket client |
| Load testing | Node.js 22 runner `load-tests/node-ws-load.mjs` (executed); k6 script `load-tests/websocket-test.js` (same scenario) |

## 8. WebSocket communication flow
```
Alice                          Server                                       Bob
  │ CHAT_MESSAGE(cmid) ───────▶ │ validate, authorize, INSERT, COMMIT
  │ ◀───── MESSAGE_ACK(SENT)    │ ──after commit, fan-out pool──────────────▶ │ CHAT_MESSAGE
  │                             │ ◀──────────────────────────── MESSAGE_DELIVERED (explicit)
  │ ◀── MESSAGE_DELIVERED ✓✓    │ lock row, upsert receipt, aggregate
  │                             │ ◀──────────────────────────── MESSAGE_READ (chat visible)
  │ ◀── MESSAGE_READ (blue ✓✓)  │
```

## 9. Database schema
Ten tables: `users`, `chat_rooms`, `room_members`, `conversations`, `conversation_participants`, `messages`, `message_receipts`, `attachments`, `message_reports`, `user_sessions`. They have foreign keys, unique constraints (including the idempotency key `(sender_id, client_message_id)` and `direct_key` for one conversation per pair), composite indexes `(conversation_id, id)` and `(room_id, id)` for keyset history, and a CHECK that a message targets exactly one chat. DDL: [database/schema.sql](database/schema.sql). Design notes: [docs/database-design.md](docs/database-design.md).

## 10. REST API
Every response uses the envelope `{"success":true,"data":…,"timestamp":…}` or `{"success":false,"error":{"code","message","details"},"timestamp":…}`. Unsafe methods require the `X-XSRF-TOKEN` header, whose value is the `XSRF-TOKEN` cookie.

| Method & path | Description |
|---|---|
| `GET /api/auth/csrf` | issue the CSRF cookie/token (useful for Postman) |
| `POST /api/auth/register` | `{username,email,password,confirmPassword,displayName?}` → 201, signed in |
| `POST /api/auth/login` | `{identifier,password}`; identifier is a username or e-mail |
| `POST /api/auth/logout` | invalidates the session and closes the user's sockets |
| `GET /api/auth/me` | current user |
| `GET /api/users?q=&page=&size=` · `GET /api/users/search?q=` | user search (paginated) |
| `GET /api/users/{id}` · `GET /api/users/online` | public profile · active users |
| `PUT /api/users/me` · `PUT /api/users/me/password` · `POST /api/users/me/avatar` · `GET /api/users/{id}/avatar` | profile settings |
| `POST /api/conversations` `{userId}` · `GET /api/conversations` · `GET /api/conversations/{id}` | open or list direct chats (with unread counts and last message) |
| `GET /api/conversations/{id}/messages?before=&size=&from=&to=` | history, newest first, keyset cursor |
| `POST /api/conversations/{id}/messages` · `GET /api/conversations/{id}/media` | REST send fallback · shared media |
| `POST /api/rooms` · `GET /api/rooms?scope=all\|mine&q=` · `GET/PUT/DELETE /api/rooms/{id}` | rooms |
| `POST /api/rooms/{id}/join` · `POST /api/rooms/{id}/leave` | membership |
| `GET/POST /api/rooms/{id}/members` · `DELETE /api/rooms/{id}/members/{userId}` · `PUT /api/rooms/{id}/members/{userId}/role` | member management |
| `GET/POST /api/rooms/{id}/messages` · `GET /api/rooms/{id}/media` | room history, send, media |
| `GET /api/messages/search?q=&conversationId=&roomId=&from=&to=&page=&size=` | search within accessible chats |
| `GET/PUT/DELETE /api/messages/{id}` | read, edit (sender), soft delete (sender, moderator, admin) |
| `POST /api/messages/{id}/read` · `POST /api/messages/delivered` `{messageIds}` | receipts over REST |
| `GET /api/messages/{id}/receipts` · `POST /api/messages/{id}/report` | message info (sender) · report |
| `POST /api/attachments/upload` (multipart `file`) · `GET /api/attachments/{id}/download?inline=` | files |
| `GET /api/admin/dashboard` · `GET /api/admin/users` · `GET /api/admin/statistics` | admin (ROLE_ADMIN) |
| `PUT /api/admin/users/{id}/status` · `PUT /api/admin/users/{id}/role` · `GET /api/admin/reports` · `POST /api/admin/reports/{id}/resolve` · `GET /api/admin/connections` | admin actions |

## 11. WebSocket message protocol
Incoming frame:
```json
{"type":"CHAT_MESSAGE","conversationId":123,"content":"Hello!","clientMessageId":"unique-client-id"}
```
Outgoing frame:
```json
{"type":"CHAT_MESSAGE","messageId":981,"conversationId":123,"senderId":7,"senderDisplayName":"Alice",
 "content":"Hello!","timestamp":"2026-11-29T05:10:03.120Z","status":"SENT","clientMessageId":"unique-client-id"}
```
Event types: `CHAT_MESSAGE`, `PRIVATE_MESSAGE`, `JOIN_ROOM`, `LEAVE_ROOM`, `TYPING_START`, `TYPING_STOP`, `MESSAGE_DELIVERED`, `MESSAGE_READ`, `USER_ONLINE`, `USER_OFFLINE`, `HEARTBEAT`, `ERROR`, plus `CONNECTED`, `MESSAGE_ACK`, `MESSAGE_EDITED`, `MESSAGE_DELETED`, `ROOM_MEMBER_UPDATED` and `ROOM_DELETED`. The full specification, with validation rules and close codes, is in [docs/websocket-protocol.md](docs/websocket-protocol.md).

## 12. Security implementation
- BCrypt password hashing (cost 10). The password hash is erased from the session principal.
- Session authentication: the cookie is `HttpOnly` and `SameSite=Lax` (`Secure` with `COOKIE_SECURE=true`); the session id rotates on login; idle timeout is 30 minutes; sessions are tracked in a registry so an admin can revoke them.
- CSRF uses a cookie-to-header token on every unsafe request, login and logout included, and is rotated on login. The WebSocket handshake is guarded by the `Origin` allow-list (blocking cross-site WebSocket hijacking) plus the SameSite cookie.
- The WebSocket handshake requires an authenticated session (401 otherwise). The sender identity always comes from the server session; client frames with unknown fields such as `senderId` are rejected.
- Authorization is enforced in services for both REST and WebSocket paths. Inaccessible chats return 404 so their ids cannot be probed.
- Input: Bean Validation, strict JSON parsing, a 4000-character message limit, a 64 KB frame limit, control-character stripping, escaped LIKE patterns, and JPA parameter binding, which rules out SQL injection.
- XSS: the UI renders all user text with `textContent`; the CSP is strict with no inline scripts; `X-Frame-Options: DENY`; `nosniff`.
- Uploads: magic-byte detection plus an allow-list (SVG, HTML and executables are rejected), random storage names, path-traversal guard, sandboxed download responses, and access checks.
- Rate limits: login (10 per 5 minutes per IP and username), registration (20 per hour per IP), WebSocket token buckets, and 10 connections per user.
- Error responses are safe: no stack traces or internal messages reach clients.

## 13. Concurrency management
- `WebSocketSessionManager` keeps `ConcurrentHashMap` registries and decides first and last connection with atomic `compute`.
- `RoomSessionManager` holds immutable membership snapshots with versioned invalidation after commit.
- Every socket is wrapped in `ConcurrentWebSocketSessionDecorator`, which makes sends thread-safe and bounded (512 KB, 10 s); slow consumers are disconnected.
- Inbound frames are processed on Tomcat NIO threads and persisted in one short transaction. Fan-out runs **after commit** on the bounded `ws-fanout` pool (8 to 32 threads, a queue of 20,000, `CallerRunsPolicy` back-pressure). There is no thread per message and no transaction is held during network I/O.
- Delivery and read acknowledgements are written in one batch transaction per ack frame, without locking message rows. Group-message aggregates are recomputed after commit by a single-threaded, coalescing `ReceiptAggregator`, so room members never contend for a lock.
- Senders lock the chat row (`UPDATE last_message_at`) before inserting the message, which avoids a foreign-key lock-upgrade deadlock found under load. Deadlock victims are retried.
- Idempotency is enforced by a unique key, so concurrent duplicates resolve to one row.
- Shutdown is graceful: sockets get 1001, the pool drains, and Tomcat shuts down gracefully.

## 14. Installation (Windows PowerShell)
Prerequisites: JDK 21 or newer (tested with JDK 23), MySQL Server 8.0, and Node.js 22 (only for load tests). Maven is not required because the project includes `mvnw.cmd`.

```powershell
cd "D:\Chat Flow"
```
```powershell
java -version
```

## 15. MySQL configuration
The setup script creates the `chatflow` database and a least-privilege `chatflow` user with a random password, applies `database/schema.sql`, and writes the credentials to `backend\chatflow-local.properties`. That file is git-ignored and imported automatically at startup. You type the root password into MySQL's own prompt.

```powershell
powershell -ExecutionPolicy Bypass -File .\database\setup-mysql.ps1
```

Alternatively, set environment variables yourself (`DB_URL`, `DB_USERNAME`, `DB_PASSWORD`). Other settings: `DB_POOL_SIZE` (default 20), `JPA_DDL_AUTO` (`update` by default, or `validate` when the schema is managed by `schema.sql`), `SESSION_TIMEOUT`, `COOKIE_SECURE`, `WS_ALLOWED_ORIGINS`, `STORAGE_DIR`, `PORT`.

To create the first platform admin, set these before the first start. Choose your own password of at least 10 characters.
```powershell
$env:CHATFLOW_ADMIN_USERNAME = "admin"; $env:CHATFLOW_ADMIN_EMAIL = "admin@example.com"; $env:CHATFLOW_ADMIN_PASSWORD = Read-Host "Admin password"
```

## 16. Running the application
```powershell
cd "D:\Chat Flow\backend"
```
```powershell
.\mvnw.cmd spring-boot:run
```
Open http://localhost:8080. If port 8080 is taken, set `$env:PORT = "8090"` and `$env:WS_ALLOWED_ORIGINS = "http://localhost:8090"` first. The benchmarks ran this way, because another program on the test machine held 8080. To build and run the jar instead:
```powershell
.\mvnw.cmd -DskipTests package
```
```powershell
java -jar target\chat-flow.jar
```
To preview the UI without MySQL, `backend\run-ui-preview.cmd` runs the app on an in-memory H2 database on port 8081. That mode is for demos only; its data is lost on exit.

## 17. Testing
```powershell
cd "D:\Chat Flow\backend"
```
```powershell
.\mvnw.cmd test
```
There are 76 automated tests, all passing (one more, a schema-export utility, is skipped unless `-DexportSchema=true` is set). They are JUnit 5 and Mockito unit tests, plus Spring Boot integration tests that run a real embedded Tomcat on a random port with H2 in MySQL mode. They exercise real HTTP (cookies and CSRF) and real WebSocket connections. Coverage includes registration, login, logout, session rotation, CSRF, unauthorized and foreign-origin handshakes, private and room messaging, room isolation and role hierarchy, persistence, keyset pagination and date filters, delivery and read receipts (including group aggregates), idempotency, presence with multiple sessions, typing, offline replay, logout closing sockets, frame size limits, edit and delete permissions with audit, search scoping, reports, upload validation (spoofed types, oversize, access control), concurrent room messaging (8 clients × 25 messages), and thread-safety of the session registry (16 threads × 500 connect/disconnect cycles). The last recorded run is in [docs/test-run.log](docs/test-run.log).

## 18. Load testing
```powershell
cd "D:\Chat Flow"
```
```powershell
node load-tests\node-ws-load.mjs --connections 500 --rooms 10 --active 0.2 --rate 1 --duration 60 --label 500-connections
```
Set `CF_ADMIN_USER` and `CF_ADMIN_PASS` to also sample server CPU, heap, DB pool and persistence latency from `/api/admin/statistics`. Start the server with `$env:REGISTER_LIMIT = "100000"` so the 500 load-test accounts can be created from one IP. With k6 installed, `k6 run load-tests\websocket-test.js` runs the same scenario.

## 19. Benchmark results
These were measured on 2026-11-29 on an i7-13700HX laptop with 16 GB of RAM, running MySQL 8.0.41. Server, database and load generator were all on the same machine. In each run, 20% of the users actively send 1 msg/s for 60 s into 10 rooms, and every client explicitly acknowledges delivery.

| | 100 connections | 250 connections | 500 connections |
|---|---|---|---|
| Connected / failed | 100 / 0 | 250 / 0 | **500 / 0** |
| Messages in / broadcast frames out | 19.5 / 212 per s | 48.8 / 1,263 per s | 97.9 / 4,983 per s |
| Delivery completeness | 100% (12,949) | 100% (77,026) | 100% (304,025) |
| Errors | 0 | 0 | 0 |
| End-to-end latency p50 / p95 / p99 | 13 / 26 / 31 ms | 17 / 40 / 59 ms | 37 / 99 / 222 ms |
| Reconnects | 10 / 10 | 25 / 25 | 50 / 50 |
| Peak server CPU / heap | 3.8% / 330 MB | 8.3% / 343 MB | 15.4% / 433 MB |

**500 concurrent connections were verified** for this scenario. Capacity beyond 500 was not tested. The load test exposed and fixed two real defects, a send deadlock and receipt lock contention. The current limit is the 20-connection DB pool, which runs saturated at 250 and above. Full report, before/after comparison and raw data: [docs/performance-report.md](docs/performance-report.md).

## 20. Limitations
- Single node: presence, room snapshots and socket registries are in memory, and sessions live in Tomcat. Running several nodes needs Redis (Spring Session plus pub/sub fan-out).
- Message search uses `LIKE '%q%'` inside the user's chats. That is correct but not index-accelerated at large scale; MySQL FULLTEXT or OpenSearch would be the next step.
- Files are stored on the local disk; a deployment would use object storage (S3 or MinIO) behind `StorageService`.
- Load tests ran with client and server on the same machine, so they share CPU and the results are a lower bound on server capacity.
- Behind a reverse proxy, rate limiting by IP needs forwarded-header configuration.

## 21. Future enhancements
Redis (Spring Session, pub/sub fan-out, presence), Docker Compose (app, MySQL, Nginx), TLS termination in Nginx, push notifications, end-to-end encryption, message reactions and threads, voice and video calls (WebRTC signalling over the same socket), FULLTEXT search, S3 storage, Prometheus and Grafana metrics, and Flyway migrations.

## Project structure
```
Chat Flow/
├── backend/                 Spring Boot application (Maven, mvnw.cmd)
│   ├── src/main/java/com/chatflow/{config,controller,service,repository,entity,dto,websocket,security,exception,util}
│   ├── src/main/resources/application.properties
│   ├── src/test/java/com/chatflow/{controller,service,websocket,integration}
│   └── run-ui-preview.cmd   H2 demo mode (no MySQL)
├── frontend/                index, login, register, chat, rooms, profile, admin (.html) + css/ js/ assets/
├── database/                schema.sql, setup-mysql.ps1
├── load-tests/              node-ws-load.mjs (executed), websocket-test.js (k6), results/
├── docs/                    architecture, websocket-protocol, database-design, performance-report, test-run.log
├── README.md
└── .gitignore
```
