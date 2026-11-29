# Chat Flow performance report

Every number below was measured on 2026-11-29 on the machine described here. The raw output of each run is in [`load-tests/results/`](../load-tests/results). Nothing in this report is estimated or extrapolated.

## Test environment

| Item | Value |
|---|---|
| Machine | Windows 11 laptop, Intel Core i7-13700HX (24 logical CPUs), 15.7 GB RAM |
| Server | `java -jar chat-flow.jar` on JDK 23.0.1, default heap settings, port 8090; Tomcat max 200 threads; HikariCP pool 20 |
| Database | MySQL 8.0.41 (local Windows service), schema from `database/schema.sql`, app started with `JPA_DDL_AUTO=validate` |
| Load generator | `load-tests/node-ws-load.mjs` on Node.js 22.14, **on the same machine** as the server and MySQL |
| k6 | not installed on this machine, so `load-tests/websocket-test.js` (same scenario) was **not** executed |

Because the client, server and database share one machine, the figures are a lower bound for a dedicated server.

## Scenario (identical for every run)

```powershell
node load-tests\node-ws-load.mjs --connections <N> --rooms 10 --active 0.2 --rate 1 --duration 60
```

1. **Provision**: N fresh accounts log in or register through the REST API, using a real session cookie and CSRF header.
2. **Rooms**: 10 public rooms; user *i* joins room *i mod 10*. User 0 created the rooms, so it is a member of all of them.
3. **Connect**: N authenticated WebSocket connections opened in batches of 50.
4. **Messaging (60 s)**: 20% of users (the *active senders*) each send 1 `CHAT_MESSAGE` per second to their room. **Every** connected client receives the room broadcast, acknowledges delivery with batched `MESSAGE_DELIVERED` frames (every 250 ms), and sends heartbeats. End-to-end latency comes from a send timestamp embedded in the message text; client and server share one clock.
5. **Reconnect**: 10% of the connections are closed and opened again.
6. **Teardown**: everything is closed.

Server CPU, heap, threads, DB pool and persistence latency were sampled every 5 s from `GET /api/admin/statistics`.

**Concurrent connections vs. active messaging users:** all N connections stay open, heartbeat, receive every message in their room and send delivery acknowledgements. Only 20% of them *originate* messages.

## Results (final build)

| Metric | 100 connections | 250 connections | 500 connections |
|---|---|---|---|
| Connections succeeded / attempted | **100 / 100** | **250 / 250** | **500 / 500** |
| Open connections reported by the server | 100 | 250 | 500 |
| Connection failure rate | 0% | 0% | 0% |
| Handshake time avg / p95 / max (ms) | 27 / 35 / 35 | 57 / 80 / 85 | 71 / 104 / 130 |
| Unexpected disconnects during the run | 0 | 0 | 0 |
| Active senders | 20 | 50 | 100 |
| Messages sent / acknowledged by server | 1,188 / 1,188 | 2,974 / 2,974 | 5,973 / 5,973 |
| Inbound message throughput | 19.5 msg/s | 48.8 msg/s | 97.9 msg/s |
| Broadcast frames expected / received | 12,949 / 12,949 | 77,026 / 77,026 | 304,025 / 304,025 |
| **Delivery completeness** | **100%** | **100%** | **100%** |
| Outbound fan-out throughput | 212 frames/s | 1,263 frames/s | 4,983 frames/s |
| WebSocket error frames | 0 (0%) | 0 (0%) | 0 (0%) |
| Send → server ACK latency p50 / p95 / p99 / max (ms) | 12 / 24 / 29 / 52 | 15 / 39 / 58 / 90 | 33 / 95 / 216 / 758 |
| **End-to-end delivery latency** p50 / p95 / p99 / max (ms) | 13 / 26 / 31 / 53 | 17 / 40 / 59 / 90 | 37 / 99 / 222 / 795 |
| Reconnects succeeded | 10 / 10 | 25 / 25 | 50 / 50 |
| Peak server process CPU | 3.8% | 8.3% | 15.4% |
| Peak whole-machine CPU (server + MySQL + load generator) | 9.2% | 17.1% | 31.9% |
| Peak JVM heap used | 330 MB | 343 MB | 433 MB |
| Peak JVM threads | 226 | 226 | 226 |
| Message persistence latency avg / p95 (ms) | 11.1 / 21.5 | 10.4 / 12.8 | 10.1 / 26.4 |
| DB probe query (`SELECT 1`) peak | 1.1 ms | 0.95 ms | 0.72 ms |
| DB pool peak active / max | 6 / 20 | 20 / 20 | 20 / 20 |
| Peak threads waiting for a DB connection | 0 | 118 | 147 |
| Fan-out queue peak depth | 0 | 0 | 0 |

Raw files: `100-connections.json`, `250-connections.json`, `500-connections.json`.

**Persistence check in MySQL after the runs**: 24,445 messages and 871,364 receipt rows were stored, and the aggregate status of every room message reached `DELIVERED`, meaning every recipient's explicit acknowledgement was recorded. `EXPLAIN` of the history query shows a range scan on `idx_messages_room_id` ("Backward index scan; Using index").

### Verdict

**500 concurrent WebSocket connections were achieved and verified** in this environment: 500/500 connected, none dropped, 100% of 304,025 broadcast frames delivered, 0 errors, p95 end-to-end latency 99 ms. This holds for the scenario above (100 active senders, rooms of 50); different traffic shapes need their own measurements. Capacity beyond 500 was **not** tested, so no claim is made about it.

## Bottlenecks found and fixed during testing

The first build (v1) was measured with the same scenario. Raw files: `baseline-v1-100-connections.json` and `baseline-v1-250-connections.json`.

| Metric (250 connections) | v1 | final |
|---|---|---|
| Errors | 4 `SERVER_BUSY` (0.13%) | 0 |
| Delivery completeness | 99.87% | 100% |
| End-to-end latency p95 / p99 / max | 171 / 222 / 392 ms | 40 / 59 / 90 ms |
| Peak threads waiting for a DB connection | 180 | 118 |

At 100 connections, v1 had already saturated the pool (20/20 active, 5 waiting), whereas the final build peaked at 6/20 active with none waiting.

1. **Deadlock on send (MySQL error 1213).** Inserting a message takes a *shared* lock on the parent room row (foreign-key check). Hibernate then flushes the `UPDATE chat_rooms SET last_message_at`, which needs an *exclusive* lock. Two concurrent senders in the same room each held S and waited for X, so they deadlocked. **Fix:** take the exclusive lock first with a targeted `UPDATE … SET last_message_at`, then INSERT the message; deadlock victims are also retried up to 3 times. A unit test pins the lock order.
2. **Receipt row-lock contention.** v1 handled every delivery acknowledgement in its own transaction with `SELECT … FOR UPDATE` on the message row, to recompute the group status. In a room of 25 to 50 members, everyone locked the same row, so the 20-connection pool was exhausted while the CPU stayed idle. **Fix:** acknowledgements are now applied in one batch transaction per ack frame, with no message-row lock. Group aggregates are recomputed after commit by a single-threaded, coalescing `ReceiptAggregator` (one grouped count query per batch), and the sender is notified only when the aggregate changes. Direct messages raise status with a monotonic conditional `UPDATE`.

A measurement error was also found and corrected. A first post-fix run reused the load-test accounts, so on connect the server (correctly) replayed old unacknowledged messages. That inflated "completeness" to 119% and produced minutes-long "latencies". Those runs are kept as `invalid-reused-accounts-*.json` for transparency and are **not** used above. The runner now creates fresh accounts per run and counts replayed frames separately (0 in the final runs).

## Remaining limits and next steps

- **DB connection pool is the current ceiling.** At 250 and 500 connections the pool runs at 20/20 with queued threads, while server CPU stays below 16%. The load is delivery-ack writes: about 500 clients × 4 ack batches per second. Latency is still well inside targets, but further scale should (a) coalesce acknowledgements across users on the server into multi-row inserts, (b) raise `DB_POOL_SIZE` (MySQL's default `max_connections` is 151), or (c) make delivery receipts for large rooms aggregate-only. None of these has been benchmarked here.
- The tail latency at 500 (p99 222 ms, max 795 ms) comes mostly from waiting for a pool connection; the median is 37 ms.
- Single-node design: horizontal scaling needs Redis pub/sub and shared sessions (see README, *Limitations*).

## How to reproduce

```powershell
cd "D:\Chat Flow\backend"
```
```powershell
$env:PORT = "8090"; $env:WS_ALLOWED_ORIGINS = "http://localhost:8090"; $env:REGISTER_LIMIT = "100000"; java -jar target\chat-flow.jar
```
In a second terminal (optionally set `CF_ADMIN_USER` and `CF_ADMIN_PASS` for server-side metrics):
```powershell
$env:CF_BASE = "http://localhost:8090"; node "D:\Chat Flow\load-tests\node-ws-load.mjs" --connections 500 --rooms 10 --active 0.2 --rate 1 --duration 60 --label 500-connections
```
