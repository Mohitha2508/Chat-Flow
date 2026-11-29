# Chat Flow WebSocket protocol

Endpoint: `ws(s)://<host>/ws/chat`, a native WebSocket with no STOMP or SockJS. Every frame is one UTF-8 JSON object with a `type` field.

## 1. Connecting

1. Sign in over REST (`POST /api/auth/login`). The server sets the `CHATFLOW_SESSION` cookie, which is HttpOnly and SameSite=Lax.
2. Open the WebSocket. The browser sends the session cookie automatically.
3. The handshake is refused when:
   - there is no authenticated HTTP session: **401**, from Spring Security and `AuthHandshakeInterceptor`;
   - the `Origin` header is not in `chatflow.websocket.allowed-origins`: **403**. This blocks cross-site WebSocket hijacking.
4. On success, the server sends `CONNECTED`. It then replays up to 100 messages that arrived while all of the user's clients were offline and that no client has acknowledged yet. Replayed frames carry `"replay": true`.

```json
{"type":"CONNECTED","sessionId":"3f1c…","userId":7,"username":"alice","serverTime":"2026-11-29T05:10:00Z",
 "heartbeatIntervalMs":25000,"idleTimeoutMs":90000,"onlineUserIds":[3,7,12]}
```

The identity of a connection is fixed at handshake time and comes from the server-side session. Client frames never carry a sender id. If a frame contains unknown properties such as `senderId`, it is rejected with `INVALID_JSON`.

## 2. Client → server frames

| type | required fields | optional | effect |
|---|---|---|---|
| `CHAT_MESSAGE` | `clientMessageId`, exactly one of `conversationId` / `roomId`, and `content` or `attachmentId` | `replyToId` | Persist and broadcast a message |
| `PRIVATE_MESSAGE` | `recipientId`, `clientMessageId`, `content` or `attachmentId` | `replyToId` | Same, but the direct conversation is created on demand |
| `JOIN_ROOM` | `roomId` | | Join a public room |
| `LEAVE_ROOM` | `roomId` | | Leave a room (the owner must transfer ownership first) |
| `TYPING_START` / `TYPING_STOP` | one of `conversationId` / `roomId` | | Relayed to the other participants, never stored |
| `MESSAGE_DELIVERED` | `messageId` or `messageIds` (≤100) | | Explicit delivery acknowledgement |
| `MESSAGE_READ` | `messageId` | | Marks this message and every earlier one in that chat as read |
| `HEARTBEAT` | | `clientTime` | Keep-alive; the server replies with `HEARTBEAT` |

Example:
```json
{"type":"CHAT_MESSAGE","conversationId":123,"content":"Hello!","clientMessageId":"0b6f1c9e-…"}
```

Validation rules:
- `content` is at most 4000 characters after trimming. Control characters other than `\n` and `\t` are stripped. Blank content is rejected unless an attachment is present.
- `clientMessageId` is 1-64 characters of `[A-Za-z0-9_.:-]`. It is the **idempotency key**, unique per sender.
- `attachmentId` must belong to a file the sender uploaded. `replyToId` must be in the same chat.
- Frames larger than 64 KB close the connection with **1009** (message too big).
- Rate limit: chat and room frames use a token bucket with a burst of 30 and a refill of 10/s per connection. Acks, typing and heartbeats have a separate bucket of 120 burst and 50/s. `TYPING_START` is throttled to once per 2 s per chat.

## 3. Server → client frames

| type | sent to | payload |
|---|---|---|
| `CONNECTED` | the new connection | see above |
| `MESSAGE_ACK` | the sending connection | `clientMessageId`, `messageId`, `status:"SENT"`, `timestamp`, `duplicate`, `message` |
| `CHAT_MESSAGE` | every connection of every participant/member, sender's other tabs included | the full message (below), plus `replay:true` for offline replay |
| `MESSAGE_EDITED` / `MESSAGE_DELETED` | same recipients | the updated message; deleted messages are tombstones |
| `MESSAGE_DELIVERED` / `MESSAGE_READ` | **Direct chats:** the sender and the acknowledging user's other connections, for every acknowledgement. **Rooms:** the sender, only when the aggregate changes; plus one read-sync frame to the reader's own connections | `messageId`, `conversationId`/`roomId`, `userId` (who acknowledged; absent on room aggregates), `receiptStatus`, `status` (aggregate), `timestamp` |
| `TYPING_START` / `TYPING_STOP` | other participants | `conversationId`/`roomId`, `userId`, `username`, `displayName` |
| `JOIN_ROOM` / `LEAVE_ROOM` / `ROOM_MEMBER_UPDATED` | room members and the affected user | `roomId`, `roomName`, `userId`, `displayName`, `action` (JOINED, ADDED, LEFT, REMOVED, ROLE_CHANGED), `role`, `actorId` |
| `ROOM_DELETED` | former members | `roomId`, `actorId` |
| `USER_ONLINE` / `USER_OFFLINE` | all other connected users | `userId`, `username`, plus `displayName` (online) or `lastSeenAt` (offline) |
| `HEARTBEAT` | requester | `serverTime`, `clientTime` echo |
| `ERROR` | requester | `code`, `message`, `clientMessageId` (when relevant), `timestamp` |

Message object, used for both REST and WebSocket:
```json
{"type":"CHAT_MESSAGE","messageId":981,"conversationId":123,"senderId":7,"senderUsername":"alice",
 "senderDisplayName":"Alice","content":"Hello!","timestamp":"2026-11-29T05:10:03.120Z","status":"SENT",
 "edited":false,"deleted":false,"clientMessageId":"0b6f1c9e-…",
 "replyTo":{"messageId":970,"senderDisplayName":"Bob","snippet":"…","deleted":false},
 "attachment":{"id":44,"filename":"plan.pdf","mimeType":"application/pdf","size":81234,"kind":"PDF",
               "downloadUrl":"/api/attachments/44/download"}}
```

`ERROR` codes: `INVALID_JSON`, `UNKNOWN_TYPE`, `BAD_REQUEST`, `NOT_FOUND` (also returned for chats you cannot access, so ids cannot be probed), `FORBIDDEN`, `RATE_LIMITED`, `TOO_MANY_CONNECTIONS`, `SERVER_BUSY`, `INTERNAL_ERROR`.

## 4. Message lifecycle and receipts

```
client                         server                                   recipients
  | CHAT_MESSAGE(cmid) ------>  | validate + authorize (server identity)
  |                             | BEGIN; INSERT message; UPDATE chat; COMMIT
  | <------ MESSAGE_ACK(SENT)   | after commit -> fan-out pool ----------> CHAT_MESSAGE
  |                             | <--------------------------------------- MESSAGE_DELIVERED (explicit ack)
  | <------ MESSAGE_DELIVERED   | lock message row, upsert receipt, recompute aggregate
  |                             | <--------------------------------------- MESSAGE_READ (chat open & visible)
  | <------ MESSAGE_READ        | advance read pointer, receipts -> READ
```

- **SENT**: persisted. A successful socket write is *not* treated as delivery.
- **DELIVERED**: the recipient's client explicitly acknowledged receipt.
- **READ**: the recipient had the chat open and visible.
- Direct messages take the recipient's status. In rooms, the aggregate becomes DELIVERED or READ only when every member who was in the room when the message was sent (sender excluded) has acknowledged. `receiptStatus` in the frame is the individual acknowledgement.
- Each acknowledgement frame is applied in one batch transaction, without locking message rows. Room aggregates are recomputed every 200 ms by a single-threaded aggregator, which coalesces many acks of the same message. Direct messages use a monotonic conditional `UPDATE`, so a status never moves backwards. Per-recipient details are always available through `GET /api/messages/{id}/receipts`.
- **Offline recipients**: unacknowledged messages from the last 7 days are replayed on the next connect.
- **Idempotency**: resending a frame with the same `clientMessageId`, for example after a reconnect, returns `MESSAGE_ACK` with `duplicate:true` and the original `messageId`. No second message is created. The browser client keeps an outbox and resends unacknowledged frames automatically after reconnecting.

## 5. Presence, heartbeats and close codes

- A user is online while at least one connection is open. `USER_ONLINE` is sent when the first connection opens and `USER_OFFLINE` when the last one closes, so several tabs or devices are handled correctly. Last-seen is persisted on connect and on the final disconnect.
- Clients send `HEARTBEAT` every 25 s. A server sweep every 30 s closes connections that have been silent for more than 90 s. The container idle timeout of 120 s is a backstop.
- The browser client force-reconnects if it receives no frame for 60 s. It reconnects with exponential backoff (1 s up to 30 s, with jitter) after checking that its session is still valid.

| code | meaning | client action |
|---|---|---|
| 1000 | normal close | none |
| 1001 | server shutting down (graceful) | reconnect |
| 1008 | policy violation, including the HTTP session being invalidated by the container | re-check session, then reconnect or sign in |
| 1009 | frame too large | fix the client |
| 4401 | HTTP session expired or logged out | go to sign-in |
| 4403 | account disabled by an admin | go to sign-in |
| 4408 | heartbeat timeout (stale connection) | reconnect |
| 4429 | too many connections for this account (default 10) | close other tabs |
