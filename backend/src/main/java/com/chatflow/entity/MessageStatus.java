package com.chatflow.entity;

/** Lifecycle of a message. Ordinal order matters: a status never moves backwards. */
public enum MessageStatus {
    SENT, DELIVERED, READ;

    public boolean isAtLeast(MessageStatus other) { return ordinal() >= other.ordinal(); }
}
