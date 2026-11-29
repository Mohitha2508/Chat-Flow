package com.chatflow.service;

import com.chatflow.dto.MessageDtos.ReceiptDto;
import com.chatflow.entity.Message;
import com.chatflow.entity.MessageReceipt;
import com.chatflow.entity.MessageStatus;
import com.chatflow.exception.ApiException;
import com.chatflow.repository.ConversationParticipantRepository;
import com.chatflow.repository.MessageReceiptRepository;
import com.chatflow.repository.MessageRepository;
import com.chatflow.repository.RoomMemberRepository;
import com.chatflow.repository.UserRepository;
import com.chatflow.service.ChatEvents.ReceiptUpdated;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Delivery and read receipts, driven only by explicit client acknowledgements. A successful socket write is
 * never treated as delivery.
 *
 * <p>Each acknowledgement frame (up to 100 message ids) is applied in ONE short transaction: the user's receipts
 * are upserted in bulk, and direct-message statuses are raised with a monotonic conditional UPDATE. No message row
 * is locked for room messages. Room aggregates (DELIVERED/READ once every recipient acknowledged) are recomputed
 * after commit by the single-threaded {@link ReceiptAggregator}, which coalesces many acknowledgements of the same
 * message into one computation. Earlier versions locked the message row per acknowledgement; under 250 concurrent
 * users that serialized every room member on the same row and exhausted the connection pool
 * (see docs/performance-report.md).</p>
 */
@Service
public class ReceiptService {

    private static final Logger log = LoggerFactory.getLogger(ReceiptService.class);
    private static final int MAX_BATCH = 100;
    private static final int MAX_READ_RANGE = 200;

    private final MessageRepository messages;
    private final MessageReceiptRepository receipts;
    private final RoomMemberRepository roomMembers;
    private final ConversationParticipantRepository participants;
    private final UserRepository users;
    private final MessageService messageService;
    private final ReceiptAggregator aggregator;
    private final ApplicationEventPublisher events;
    private final MetricsService metrics;
    private final TransactionTemplate tx;

    public ReceiptService(MessageRepository messages, MessageReceiptRepository receipts,
                          RoomMemberRepository roomMembers, ConversationParticipantRepository participants,
                          UserRepository users, MessageService messageService, ReceiptAggregator aggregator,
                          ApplicationEventPublisher events, MetricsService metrics, PlatformTransactionManager txm) {
        this.messages = messages;
        this.receipts = receipts;
        this.roomMembers = roomMembers;
        this.participants = participants;
        this.users = users;
        this.messageService = messageService;
        this.aggregator = aggregator;
        this.events = events;
        this.metrics = metrics;
        this.tx = new TransactionTemplate(txm);
    }

    private record BatchResult(int applied, List<Long> roomMessageIds) { }

    /** Records DELIVERED acknowledgements. Unknown, foreign, deleted or own messages are ignored. */
    public int markDelivered(long userId, Collection<Long> messageIds) {
        List<Long> ids = new LinkedHashSet<>(messageIds).stream().filter(java.util.Objects::nonNull).limit(MAX_BATCH).toList();
        int applied = applyBatch(userId, ids, MessageStatus.DELIVERED);
        metrics.deliveryAcks.add(applied);
        return applied;
    }

    /**
     * Marks every message up to and including {@code messageId} in that chat as READ for the user and advances
     * their read pointer (which drives unread counts).
     */
    public Map<String, Object> markReadUpTo(long userId, long messageId) {
        record Range(boolean direct, long targetId, List<Long> ids) { }
        Range range = tx.execute(s -> {
            Message m = messages.findById(messageId).orElseThrow(() -> ApiException.notFound("Message"));
            messageService.requireAccess(m, userId);
            boolean direct = m.getConversation() != null;
            long targetId = direct ? m.getConversation().getId() : m.getRoom().getId();
            long previous = direct
                    ? participants.findByConversationIdAndUserId(targetId, userId).map(p -> p.getLastReadMessageId()).orElse(0L)
                    : roomMembers.findByRoomIdAndUserId(targetId, userId).map(r -> r.getLastReadMessageId()).orElse(0L);
            if (direct) participants.advanceLastRead(targetId, userId, messageId);
            else roomMembers.advanceLastRead(targetId, userId, messageId);
            List<Long> ids = previous >= messageId ? List.of() : direct
                    ? messages.conversationIdsInRange(targetId, previous, messageId, userId, PageRequest.of(0, MAX_READ_RANGE))
                    : messages.roomIdsInRange(targetId, previous, messageId, userId, PageRequest.of(0, MAX_READ_RANGE));
            return new Range(direct, targetId, ids);
        });

        int applied = 0;
        for (int i = 0; i < range.ids().size(); i += MAX_BATCH) {
            applied += applyBatch(userId, range.ids().subList(i, Math.min(range.ids().size(), i + MAX_BATCH)), MessageStatus.READ);
        }
        metrics.readAcks.add(applied);
        if (!range.direct()) {
            // One read-sync frame to the reader's own connections (clears unread badges in their other tabs).
            events.publishEvent(new ReceiptUpdated("MESSAGE_READ", messageId, null, range.targetId(), userId, userId,
                    MessageStatus.READ.name(), null, Instant.now()));
        }
        return Map.of(range.direct() ? "conversationId" : "roomId", range.targetId(),
                "lastReadMessageId", messageId, "messagesMarked", applied);
    }

    private int applyBatch(long userId, List<Long> ids, MessageStatus target) {
        if (ids.isEmpty()) return 0;
        for (int attempt = 1; ; attempt++) {
            try {
                BatchResult r = tx.execute(s -> applyInTransaction(userId, ids, target));
                if (r == null) return 0;
                aggregator.markDirty(r.roomMessageIds()); // after commit: the aggregator sees these receipts
                return r.applied();
            } catch (DataIntegrityViolationException | PessimisticLockingFailureException e) {
                // Same user acknowledging the same message from two tabs at once, or a lock timeout.
                // The transaction rolled back; the retry sees the other writer's committed rows.
                if (attempt >= 3) {
                    log.debug("Receipt batch for user {} not applied: {}", userId, e.getMessage());
                    return 0;
                }
                metrics.lockRetries.increment();
            } catch (ApiException e) {
                return 0;
            }
        }
    }

    private BatchResult applyInTransaction(long userId, List<Long> ids, MessageStatus target) {
        List<Message> eligible = messages.findForReceipts(ids).stream()
                .filter(m -> !m.isDeleted() && !m.getSender().getId().equals(userId) && messageService.canAccess(m, userId))
                .toList();
        if (eligible.isEmpty()) return new BatchResult(0, List.of());

        Map<Long, MessageReceipt> existing = receipts.findByUserIdAndMessageIdIn(userId,
                        eligible.stream().map(Message::getId).toList()).stream()
                .collect(Collectors.toMap(r -> r.getMessage().getId(), Function.identity(), (a, b) -> a, LinkedHashMap::new));

        Instant now = Instant.now();
        List<MessageReceipt> toSave = new ArrayList<>();
        List<Message> changed = new ArrayList<>();
        for (Message m : eligible) {
            MessageReceipt r = existing.get(m.getId());
            if (r != null && r.getStatus().isAtLeast(target)) continue;
            if (r == null) {
                r = new MessageReceipt();
                r.setMessage(m);
                r.setUser(users.getReferenceById(userId));
            }
            if (r.getDeliveredAt() == null) {
                r.setDeliveredAt(now);
                Duration sinceSent = Duration.between(m.getCreatedAt(), now);
                if (sinceSent.compareTo(Duration.ofMinutes(1)) < 0) metrics.deliveryAckLatency.recordNanos(sinceSent.toNanos());
            }
            if (target == MessageStatus.READ) r.setReadAt(now);
            r.setStatus(target);
            toSave.add(r);
            changed.add(m);
        }
        if (toSave.isEmpty()) return new BatchResult(0, List.of());
        receipts.saveAll(toSave);
        receipts.flush();

        List<Long> directIds = changed.stream().filter(m -> m.getConversation() != null).map(Message::getId).toList();
        List<Long> roomIds = changed.stream().filter(m -> m.getRoom() != null).map(Message::getId).toList();
        if (!directIds.isEmpty()) {
            // Direct messages have exactly one recipient, so the aggregate is simply that recipient's status.
            messages.raiseStatus(directIds, target, target == MessageStatus.READ
                    ? EnumSet.of(MessageStatus.SENT, MessageStatus.DELIVERED) : EnumSet.of(MessageStatus.SENT));
            String type = target == MessageStatus.READ ? "MESSAGE_READ" : "MESSAGE_DELIVERED";
            for (Message m : changed) {
                if (m.getConversation() == null) continue;
                events.publishEvent(new ReceiptUpdated(type, m.getId(), m.getConversation().getId(), null,
                        m.getSender().getId(), userId, target.name(), target.name(), now));
            }
        }
        return new BatchResult(changed.size(), roomIds);
    }

    /** Per-recipient receipts ("message info"); visible to the sender only. */
    @Transactional(readOnly = true)
    public List<ReceiptDto> receiptsFor(long messageId, long me) {
        Message m = messages.findById(messageId).orElseThrow(() -> ApiException.notFound("Message"));
        messageService.requireAccess(m, me);
        if (!m.getSender().getId().equals(me)) throw ApiException.forbidden("Only the sender can view receipts");
        return receipts.findForMessage(messageId).stream()
                .map(r -> new ReceiptDto(r.getUser().getId(), r.getUser().getUsername(), r.getUser().getDisplayName(),
                        r.getStatus().name(), r.getDeliveredAt(), r.getReadAt()))
                .toList();
    }
}
