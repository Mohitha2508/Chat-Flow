package com.chatflow.entity;

/** Ordered by privilege: MEMBER < ADMIN < OWNER. */
public enum RoomRole {
    MEMBER, ADMIN, OWNER;

    public boolean canModerate() { return this == ADMIN || this == OWNER; }
}
