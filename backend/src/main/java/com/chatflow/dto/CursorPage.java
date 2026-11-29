package com.chatflow.dto;

import java.util.List;

/**
 * Keyset pagination for message history. Items are newest-first; pass {@code nextCursor} as
 * {@code before} to load the next (older) page. Stable under concurrent inserts, unlike OFFSET.
 */
public record CursorPage<T>(List<T> items, Long nextCursor, boolean hasMore) { }
