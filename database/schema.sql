-- =====================================================================
--  Chat Flow - MySQL 8 schema
--  Derived from the JPA entities (Hibernate MySQLDialect) and reviewed.
--  The application can also create/update this schema itself
--  (JPA_DDL_AUTO=update, the default). To manage the schema with this
--  script instead, apply it and start the app with JPA_DDL_AUTO=validate.
--
--  All timestamps are UTC, DATETIME(6). Character set utf8mb4 (emoji safe).
-- =====================================================================

CREATE DATABASE IF NOT EXISTS chatflow
  DEFAULT CHARACTER SET utf8mb4
  DEFAULT COLLATE utf8mb4_0900_ai_ci;
USE chatflow;

-- ---------------------------------------------------------------------
-- users: accounts. password_hash is BCrypt; plain text is never stored.
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS users (
  id                    BIGINT       NOT NULL AUTO_INCREMENT,
  username              VARCHAR(32)  NOT NULL,
  email                 VARCHAR(120) NOT NULL,
  password_hash         VARCHAR(100) NOT NULL,
  display_name          VARCHAR(64)  NOT NULL,
  bio                   VARCHAR(280),
  role                  ENUM('ADMIN','USER') NOT NULL,
  enabled               BIT          NOT NULL,
  avatar_attachment_id  BIGINT,
  last_seen_at          DATETIME(6),
  created_at            DATETIME(6)  NOT NULL,
  updated_at            DATETIME(6)  NOT NULL,
  PRIMARY KEY (id),
  CONSTRAINT uk_users_username UNIQUE (username),
  CONSTRAINT uk_users_email UNIQUE (email),
  INDEX idx_users_display_name (display_name),
  INDEX idx_users_last_seen (last_seen_at)
) ENGINE=InnoDB;

-- ---------------------------------------------------------------------
-- attachments: metadata of uploaded files (bytes live in the storage dir).
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS attachments (
  id                 BIGINT       NOT NULL AUTO_INCREMENT,
  uploader_id        BIGINT       NOT NULL,
  original_filename  VARCHAR(200) NOT NULL,
  stored_filename    VARCHAR(80)  NOT NULL,
  mime_type          VARCHAR(100) NOT NULL,
  size_bytes         BIGINT       NOT NULL,
  sha256             VARCHAR(64)  NOT NULL,
  kind               ENUM('DOCUMENT','IMAGE','PDF') NOT NULL,
  created_at         DATETIME(6)  NOT NULL,
  updated_at         DATETIME(6)  NOT NULL,
  PRIMARY KEY (id),
  CONSTRAINT uk_attachments_stored_name UNIQUE (stored_filename),
  INDEX idx_attachments_uploader (uploader_id),
  CONSTRAINT fk_attachments_uploader FOREIGN KEY (uploader_id) REFERENCES users (id)
) ENGINE=InnoDB;

-- ---------------------------------------------------------------------
-- chat_rooms: group rooms (soft-deleted via deleted_at).
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS chat_rooms (
  id               BIGINT       NOT NULL AUTO_INCREMENT,
  name             VARCHAR(64)  NOT NULL,
  description      VARCHAR(500),
  visibility       ENUM('PRIVATE','PUBLIC') NOT NULL,
  owner_id         BIGINT       NOT NULL,
  last_message_at  DATETIME(6),
  deleted_at       DATETIME(6),
  created_at       DATETIME(6)  NOT NULL,
  updated_at       DATETIME(6)  NOT NULL,
  PRIMARY KEY (id),
  CONSTRAINT uk_rooms_name UNIQUE (name),
  INDEX idx_rooms_visibility (visibility, deleted_at),
  INDEX idx_rooms_last_message (last_message_at),
  CONSTRAINT fk_rooms_owner FOREIGN KEY (owner_id) REFERENCES users (id)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS room_members (
  id                    BIGINT      NOT NULL AUTO_INCREMENT,
  room_id               BIGINT      NOT NULL,
  user_id               BIGINT      NOT NULL,
  role                  ENUM('ADMIN','MEMBER','OWNER') NOT NULL,
  last_read_message_id  BIGINT      NOT NULL,
  created_at            DATETIME(6) NOT NULL,
  updated_at            DATETIME(6) NOT NULL,
  PRIMARY KEY (id),
  CONSTRAINT uk_room_members_room_user UNIQUE (room_id, user_id),
  INDEX idx_room_members_user (user_id),
  CONSTRAINT fk_room_members_room FOREIGN KEY (room_id) REFERENCES chat_rooms (id),
  CONSTRAINT fk_room_members_user FOREIGN KEY (user_id) REFERENCES users (id)
) ENGINE=InnoDB;

-- ---------------------------------------------------------------------
-- conversations: one-to-one chats. direct_key = "minUserId:maxUserId".
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS conversations (
  id               BIGINT      NOT NULL AUTO_INCREMENT,
  direct_key       VARCHAR(48) NOT NULL,
  last_message_at  DATETIME(6),
  created_at       DATETIME(6) NOT NULL,
  updated_at       DATETIME(6) NOT NULL,
  PRIMARY KEY (id),
  CONSTRAINT uk_conversations_direct_key UNIQUE (direct_key),
  INDEX idx_conversations_last_message (last_message_at)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS conversation_participants (
  id                    BIGINT      NOT NULL AUTO_INCREMENT,
  conversation_id       BIGINT      NOT NULL,
  user_id               BIGINT      NOT NULL,
  last_read_message_id  BIGINT      NOT NULL,
  created_at            DATETIME(6) NOT NULL,
  updated_at            DATETIME(6) NOT NULL,
  PRIMARY KEY (id),
  CONSTRAINT uk_conv_participants_conv_user UNIQUE (conversation_id, user_id),
  INDEX idx_conv_participants_user (user_id),
  CONSTRAINT fk_conv_participants_conv FOREIGN KEY (conversation_id) REFERENCES conversations (id),
  CONSTRAINT fk_conv_participants_user FOREIGN KEY (user_id) REFERENCES users (id)
) ENGINE=InnoDB;

-- ---------------------------------------------------------------------
-- messages: exactly one of conversation_id / room_id is set.
-- (sender_id, client_message_id) is the idempotency key.
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS messages (
  id                 BIGINT      NOT NULL AUTO_INCREMENT,
  conversation_id    BIGINT,
  room_id            BIGINT,
  sender_id          BIGINT      NOT NULL,
  content            TEXT,
  client_message_id  VARCHAR(64),
  reply_to_id        BIGINT,
  attachment_id      BIGINT,
  status             ENUM('DELIVERED','READ','SENT') NOT NULL,
  edit_count         INT         NOT NULL,
  edited_at          DATETIME(6),
  original_content   TEXT,
  deleted_at         DATETIME(6),
  deleted_by_id      BIGINT,
  created_at         DATETIME(6) NOT NULL,
  updated_at         DATETIME(6) NOT NULL,
  PRIMARY KEY (id),
  CONSTRAINT uk_messages_sender_client_id UNIQUE (sender_id, client_message_id),
  INDEX idx_messages_conversation_id (conversation_id, id),
  INDEX idx_messages_room_id (room_id, id),
  INDEX idx_messages_created_at (created_at),
  CONSTRAINT chk_messages_target CHECK ((conversation_id IS NULL) <> (room_id IS NULL)),
  CONSTRAINT fk_messages_conversation FOREIGN KEY (conversation_id) REFERENCES conversations (id),
  CONSTRAINT fk_messages_room FOREIGN KEY (room_id) REFERENCES chat_rooms (id),
  CONSTRAINT fk_messages_sender FOREIGN KEY (sender_id) REFERENCES users (id),
  CONSTRAINT fk_messages_reply_to FOREIGN KEY (reply_to_id) REFERENCES messages (id),
  CONSTRAINT fk_messages_attachment FOREIGN KEY (attachment_id) REFERENCES attachments (id)
) ENGINE=InnoDB;

-- ---------------------------------------------------------------------
-- message_receipts: per-recipient delivery/read acknowledgements.
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS message_receipts (
  id            BIGINT      NOT NULL AUTO_INCREMENT,
  message_id    BIGINT      NOT NULL,
  user_id       BIGINT      NOT NULL,
  status        ENUM('DELIVERED','READ','SENT') NOT NULL,
  delivered_at  DATETIME(6),
  read_at       DATETIME(6),
  created_at    DATETIME(6) NOT NULL,
  updated_at    DATETIME(6) NOT NULL,
  PRIMARY KEY (id),
  CONSTRAINT uk_receipts_message_user UNIQUE (message_id, user_id),
  INDEX idx_receipts_user (user_id),
  CONSTRAINT fk_receipts_message FOREIGN KEY (message_id) REFERENCES messages (id),
  CONSTRAINT fk_receipts_user FOREIGN KEY (user_id) REFERENCES users (id)
) ENGINE=InnoDB;

-- ---------------------------------------------------------------------
-- message_reports: moderation queue.
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS message_reports (
  id              BIGINT       NOT NULL AUTO_INCREMENT,
  message_id      BIGINT       NOT NULL,
  reporter_id     BIGINT       NOT NULL,
  reason          VARCHAR(500) NOT NULL,
  status          ENUM('DISMISSED','OPEN','RESOLVED') NOT NULL,
  resolved_at     DATETIME(6),
  resolved_by_id  BIGINT,
  created_at      DATETIME(6)  NOT NULL,
  updated_at      DATETIME(6)  NOT NULL,
  PRIMARY KEY (id),
  CONSTRAINT uk_reports_message_reporter UNIQUE (message_id, reporter_id),
  INDEX idx_reports_status (status, created_at),
  CONSTRAINT fk_reports_message FOREIGN KEY (message_id) REFERENCES messages (id),
  CONSTRAINT fk_reports_reporter FOREIGN KEY (reporter_id) REFERENCES users (id)
) ENGINE=InnoDB;

-- ---------------------------------------------------------------------
-- user_sessions: audit trail of WebSocket connections.
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS user_sessions (
  id                 BIGINT       NOT NULL AUTO_INCREMENT,
  user_id            BIGINT       NOT NULL,
  ws_session_id      VARCHAR(64)  NOT NULL,
  http_session_hash  VARCHAR(64),
  ip_address         VARCHAR(64),
  user_agent         VARCHAR(255),
  connected_at       DATETIME(6)  NOT NULL,
  last_heartbeat_at  DATETIME(6),
  disconnected_at    DATETIME(6),
  close_reason       VARCHAR(120),
  created_at         DATETIME(6)  NOT NULL,
  updated_at         DATETIME(6)  NOT NULL,
  PRIMARY KEY (id),
  CONSTRAINT uk_user_sessions_ws_id UNIQUE (ws_session_id),
  INDEX idx_user_sessions_user (user_id, connected_at),
  INDEX idx_user_sessions_open (disconnected_at),
  CONSTRAINT fk_user_sessions_user FOREIGN KEY (user_id) REFERENCES users (id)
) ENGINE=InnoDB;
