# Chat Flow database design (MySQL 8)

The canonical DDL is in [`database/schema.sql`](../database/schema.sql). It was generated from the JPA entities with Hibernate's MySQL dialect, then reviewed and given a CHECK constraint. Every table has a `BIGINT AUTO_INCREMENT` primary key plus `created_at` and `updated_at`, stored as UTC `DATETIME(6)`. The character set is utf8mb4.

## Entity relationships

```
users 1──* attachments (uploader)
users 1──* chat_rooms (owner)            chat_rooms 1──* room_members *──1 users
users 1──* conversation_participants *──1 conversations
conversations 1──* messages *──1 chat_rooms      (exactly one of the two is set: chk_messages_target)
messages *──1 users (sender)   messages *──1 messages (reply_to)   messages *──1 attachments
messages 1──* message_receipts *──1 users
messages 1──* message_reports *──1 users (reporter)
users 1──* user_sessions
```

| Table | Purpose | Key constraints and indexes |
|---|---|---|
| `users` | accounts, BCrypt `password_hash`, role, enabled flag, `last_seen_at` | `UNIQUE(username)`, `UNIQUE(email)`, index on `display_name` and `last_seen_at` |
| `chat_rooms` | group rooms, `visibility` PUBLIC/PRIVATE, soft delete through `deleted_at` | `UNIQUE(name)`; on delete the name is suffixed so it can be reused; `(visibility, deleted_at)` |
| `room_members` | membership, `role` OWNER/ADMIN/MEMBER, `last_read_message_id` | `UNIQUE(room_id, user_id)`, `(user_id)` |
| `conversations` | one-to-one chats | `UNIQUE(direct_key)`, where `direct_key` = "minId:maxId", guarantees one conversation per pair even under concurrent creation |
| `conversation_participants` | the two participants, plus `last_read_message_id` | `UNIQUE(conversation_id, user_id)`, `(user_id)` |
| `messages` | text, reply, attachment, aggregate `status`, edit audit, soft delete | `UNIQUE(sender_id, client_message_id)` for idempotency; `(conversation_id, id)` and `(room_id, id)` for history; `(created_at)` for statistics |
| `message_receipts` | per-recipient DELIVERED/READ with timestamps | `UNIQUE(message_id, user_id)`, `(user_id)` |
| `attachments` | file metadata: sanitized name, random stored name, detected MIME, size, SHA-256 | `UNIQUE(stored_filename)`, `(uploader_id)` |
| `message_reports` | moderation queue | `UNIQUE(message_id, reporter_id)`, `(status, created_at)` |
| `user_sessions` | audit of every WebSocket connection: SHA-256 of the HTTP session id (never the raw id), IP, user agent, connect/disconnect, close reason | `UNIQUE(ws_session_id)`, `(user_id, connected_at)`, `(disconnected_at)` |

## Query design

| Use case | Query shape | Index used |
|---|---|---|
| Message history | keyset: `WHERE conversation_id=? AND id<? ORDER BY id DESC LIMIT n+1` | `idx_messages_conversation_id` / `idx_messages_room_id`; constant cost at any depth, unlike OFFSET |
| Date filtering | the same query plus `created_at >= ? AND created_at < ?` | the same composite index; rows are filtered within the chat |
| Unread counts | one grouped query per user: `COUNT(*) WHERE m.id > p.last_read_message_id` across all chats | the composite index (range on id) |
| Recent conversations | participations of the user ordered by `last_message_at`, then a batch query for "other user", unread counts and last messages | `idx_conv_participants_user`; 4 queries in total regardless of how many conversations |
| User search | `username LIKE 'q%'` (prefix) or `display_name LIKE '%q%'` | unique username index for the prefix branch |
| Message search | `LIKE '%q%'` restricted by subqueries to the user's chats, paginated | chat indexes; see Limitations for FULLTEXT |
| Room fan-out and authorization | `SELECT user_id FROM room_members WHERE room_id=?`, cached in memory (RoomSessionManager) | `uk_room_members_room_user` |

All LIKE patterns are built with an escape character (`!`), so user input such as `%` or `_` is matched literally. Every query is parameterized through JPA, so SQL injection is not possible from request data.

## Transactions

- **Send**: one short transaction inserts the message, updates `last_message_at` and advances the sender's read pointer. The WebSocket broadcast happens after commit (`@TransactionalEventListener(AFTER_COMMIT)`) on a separate pool, so no database connection is held during network I/O.
- **Idempotency race**: if two identical submissions race, the unique key `(sender_id, client_message_id)` rejects the second, and the service returns the stored message.
- **Send lock order**: `UPDATE chat_rooms/conversations SET last_message_at` runs *before* the message `INSERT`. Inserting first takes a shared foreign-key lock on the chat row, and the later update then deadlocks with a concurrent sender. This was observed under load (MySQL error 1213) and fixed; deadlock victims are retried.
- **Receipts**: one transaction per acknowledgement frame upserts up to 100 receipts in bulk, without locking message rows. Room aggregates are recomputed after commit by a single-threaded aggregator, using one grouped count query per batch and a monotonic conditional `UPDATE`.
- **Conversation creation**: runs in its own transaction; a unique-key violation on `direct_key` falls back to reading the winner's row.

## Soft-delete and edit policy

- Deleting a message sets `deleted_at` and `deleted_by_id`. Every API and socket response then returns a tombstone (`deleted:true`, no content, no attachment, no reply preview). The row is kept so replies, receipts and moderation reports stay referentially consistent. Admins see the reported content in the moderation queue.
- Editing keeps the first version in `original_content`, increments `edit_count` and sets `edited_at`. Clients show "edited". Deleted messages cannot be edited (HTTP 410).
- Deleting a room sets `deleted_at`. Members lose access immediately, and the history is retained.

## Connection pool

HikariCP (`ChatFlowHikariPool`): maximum 20 connections (`DB_POOL_SIZE`), minimum 5 idle, 5 s connection timeout, prepared-statement caching and `rewriteBatchedStatements` turned on. The admin statistics endpoint shows active, idle and waiting counts live.
