package com.chatflow.websocket;

import com.chatflow.repository.RoomMemberRepository;
import com.chatflow.service.ChatEvents.RoomDeleted;
import com.chatflow.service.ChatEvents.RoomMembershipChanged;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe room membership cache used for authorization and fan-out of room traffic.
 *
 * <p>Each room maps to an immutable snapshot of member ids. Membership changes bump a per-room version
 * and evict the snapshot after the database transaction commits; a loader only installs a snapshot if
 * the version did not change while it was querying, so a stale read can never overwrite a newer change.
 * Readers never lock, and rooms are isolated: a user only receives traffic for rooms in whose snapshot
 * they appear.</p>
 */
@Component
public class RoomSessionManager {

    private final RoomMemberRepository members;
    private final ConcurrentHashMap<Long, Set<Long>> snapshots = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, AtomicLong> versions = new ConcurrentHashMap<>();

    public RoomSessionManager(RoomMemberRepository members) {
        this.members = members;
    }

    public Set<Long> members(long roomId) {
        Set<Long> cached = snapshots.get(roomId);
        if (cached != null) return cached;
        AtomicLong version = versions.computeIfAbsent(roomId, k -> new AtomicLong());
        long seen = version.get();
        Set<Long> loaded = Set.copyOf(members.findUserIds(roomId));
        Set<Long> installed = snapshots.compute(roomId, (k, cur) -> cur != null ? cur : (version.get() == seen ? loaded : null));
        return installed != null ? installed : loaded;
    }

    public boolean isMember(long roomId, long userId) {
        return members(roomId).contains(userId);
    }

    public void invalidate(long roomId) {
        versions.computeIfAbsent(roomId, k -> new AtomicLong()).incrementAndGet();
        snapshots.remove(roomId);
    }

    public int cachedRooms() {
        return snapshots.size();
    }

    @Order(0)
    @TransactionalEventListener(fallbackExecution = true)
    public void onMembershipChanged(RoomMembershipChanged e) {
        invalidate(e.roomId());
    }

    @Order(0)
    @TransactionalEventListener(fallbackExecution = true)
    public void onRoomDeleted(RoomDeleted e) {
        invalidate(e.roomId());
    }
}
