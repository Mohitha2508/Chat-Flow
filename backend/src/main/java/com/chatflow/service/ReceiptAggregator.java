package com.chatflow.service;

import com.chatflow.entity.Message;
import com.chatflow.entity.MessageStatus;
import com.chatflow.repository.MessageReceiptRepository;
import com.chatflow.repository.MessageRepository;
import com.chatflow.repository.RoomMemberRepository;
import com.chatflow.service.ChatEvents.ReceiptUpdated;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Recomputes the aggregate status of room messages after their receipts change.
 *
 * <p>Acknowledging threads only add message ids to a concurrent "dirty" set (after their receipts commit).
 * A single scheduled worker drains the set every 200 ms, counts receipts for the whole batch in one grouped
 * query, and raises a message's status when every recipient has delivered/read it. Because only one thread
 * computes aggregates, and it reads committed receipts, there is no lost-update race and no row contention
 * between room members. Fifty members acknowledging the same message cost one computation, not fifty locks.
 * The sender is notified only when the aggregate actually changes.</p>
 */
@Component
public class ReceiptAggregator {

    private static final Logger log = LoggerFactory.getLogger(ReceiptAggregator.class);
    private static final int MAX_PER_FLUSH = 1000;

    private final Set<Long> dirty = ConcurrentHashMap.newKeySet();
    private final MessageRepository messages;
    private final MessageReceiptRepository receipts;
    private final RoomMemberRepository roomMembers;
    private final ApplicationEventPublisher events;
    private final MetricsService metrics;
    private final TransactionTemplate tx;

    public ReceiptAggregator(MessageRepository messages, MessageReceiptRepository receipts,
                             RoomMemberRepository roomMembers, ApplicationEventPublisher events,
                             MetricsService metrics, PlatformTransactionManager txm) {
        this.messages = messages;
        this.receipts = receipts;
        this.roomMembers = roomMembers;
        this.events = events;
        this.metrics = metrics;
        this.tx = new TransactionTemplate(txm);
    }

    public void markDirty(Collection<Long> roomMessageIds) {
        if (roomMessageIds != null && !roomMessageIds.isEmpty()) dirty.addAll(roomMessageIds);
    }

    public int pending() {
        return dirty.size();
    }

    @Scheduled(fixedDelay = 200)
    public void flush() {
        if (dirty.isEmpty()) return;
        List<Long> batch = new ArrayList<>();
        for (Iterator<Long> it = dirty.iterator(); it.hasNext() && batch.size() < MAX_PER_FLUSH; ) {
            batch.add(it.next());
            it.remove();
        }
        try {
            tx.executeWithoutResult(s -> recompute(batch));
        } catch (RuntimeException e) {
            log.warn("Receipt aggregation failed, will retry {} message(s): {}", batch.size(), e.getMessage());
            dirty.addAll(batch);
        }
    }

    private void recompute(List<Long> ids) {
        Map<Long, long[]> counts = new HashMap<>(); // id -> [deliveredOrRead, read]
        for (Object[] row : receipts.countByMessageAndStatus(ids)) {
            long[] c = counts.computeIfAbsent((Long) row[0], k -> new long[2]);
            MessageStatus st = (MessageStatus) row[1];
            long n = (Long) row[2];
            if (st.isAtLeast(MessageStatus.DELIVERED)) c[0] += n;
            if (st == MessageStatus.READ) c[1] += n;
        }
        Instant now = Instant.now();
        for (Message m : messages.findForReceipts(ids)) {
            if (m.getRoom() == null || m.isDeleted()) continue;
            long[] c = counts.getOrDefault(m.getId(), new long[2]);
            long recipients = roomMembers.countRecipients(m.getRoom().getId(), m.getSender().getId(), m.getCreatedAt());
            if (recipients == 0) continue;
            MessageStatus next = c[1] >= recipients ? MessageStatus.READ
                    : c[0] >= recipients ? MessageStatus.DELIVERED : MessageStatus.SENT;
            if (next.ordinal() <= m.getStatus().ordinal()) continue;
            EnumSet<MessageStatus> lower = next == MessageStatus.READ
                    ? EnumSet.of(MessageStatus.SENT, MessageStatus.DELIVERED) : EnumSet.of(MessageStatus.SENT);
            if (messages.raiseStatus(List.of(m.getId()), next, lower) == 0) continue;
            metrics.aggregateUpdates.increment();
            events.publishEvent(new ReceiptUpdated(next == MessageStatus.READ ? "MESSAGE_READ" : "MESSAGE_DELIVERED",
                    m.getId(), null, m.getRoom().getId(), m.getSender().getId(), null, null, next.name(), now));
        }
    }
}
