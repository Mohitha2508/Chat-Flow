package com.chatflow.service;

import com.chatflow.dto.CursorPage;
import com.chatflow.dto.MessageDtos;
import com.chatflow.dto.MessageDtos.MessageDto;
import com.chatflow.dto.MessageDtos.SendResult;
import com.chatflow.dto.PageResponse;
import com.chatflow.entity.Attachment;
import com.chatflow.entity.ChatRoom;
import com.chatflow.entity.Conversation;
import com.chatflow.entity.Message;
import com.chatflow.entity.MessageReport;
import com.chatflow.entity.RoomRole;
import com.chatflow.exception.ApiException;
import com.chatflow.repository.AttachmentRepository;
import com.chatflow.repository.ChatRoomRepository;
import com.chatflow.repository.ConversationParticipantRepository;
import com.chatflow.repository.ConversationRepository;
import com.chatflow.repository.MessageReportRepository;
import com.chatflow.repository.MessageRepository;
import com.chatflow.repository.RoomMemberRepository;
import com.chatflow.repository.UserRepository;
import com.chatflow.service.ChatEvents.MessageChanged;
import com.chatflow.service.ChatEvents.MessageCreated;
import com.chatflow.util.TextUtils;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Message lifecycle: validate, authorize, persist (one short transaction), then publish an event that the
 * WebSocket layer broadcasts after commit. Idempotency: (sender, clientMessageId) is unique, so a retried
 * submission returns the original message instead of creating a duplicate.
 */
@Service
public class MessageService {

    public static final Instant MIN_TIME = Instant.parse("2000-01-01T00:00:00Z");
    private static final Pattern CLIENT_ID = Pattern.compile("^[A-Za-z0-9_.:-]{1,64}$");

    private final MessageRepository messages;
    private final ConversationRepository conversationRepo;
    private final ConversationParticipantRepository participants;
    private final ChatRoomRepository rooms;
    private final RoomMemberRepository roomMembers;
    private final UserRepository users;
    private final AttachmentRepository attachments;
    private final MessageReportRepository reports;
    private final ConversationService conversations;
    private final RoomService roomService;
    private final ApplicationEventPublisher events;
    private final MetricsService metrics;
    private final TransactionTemplate tx;
    private final TransactionTemplate readTx;

    public MessageService(MessageRepository messages, ConversationRepository conversationRepo,
                          ConversationParticipantRepository participants, ChatRoomRepository rooms,
                          RoomMemberRepository roomMembers, UserRepository users, AttachmentRepository attachments,
                          MessageReportRepository reports, ConversationService conversations, RoomService roomService,
                          ApplicationEventPublisher events, MetricsService metrics, PlatformTransactionManager txm) {
        this.messages = messages;
        this.conversationRepo = conversationRepo;
        this.participants = participants;
        this.rooms = rooms;
        this.roomMembers = roomMembers;
        this.users = users;
        this.attachments = attachments;
        this.reports = reports;
        this.conversations = conversations;
        this.roomService = roomService;
        this.events = events;
        this.metrics = metrics;
        this.tx = new TransactionTemplate(txm);
        this.readTx = new TransactionTemplate(txm);
        this.readTx.setReadOnly(true);
    }

    // ------------------------------------------------------------------ sending

    public SendResult sendToConversation(long senderId, long conversationId, String content, String clientMessageId,
                                         Long replyToId, Long attachmentId) {
        conversations.requireParticipant(conversationId, senderId);
        return persist(senderId, conversationId, null, content, clientMessageId, replyToId, attachmentId);
    }

    public SendResult sendToRoom(long senderId, long roomId, String content, String clientMessageId,
                                 Long replyToId, Long attachmentId) {
        roomService.requireMember(roomId, senderId);
        return persist(senderId, null, roomId, content, clientMessageId, replyToId, attachmentId);
    }

    private SendResult persist(long senderId, Long conversationId, Long roomId, String rawContent,
                               String clientMessageId, Long replyToId, Long attachmentId) {
        String content = TextUtils.trimToNull(TextUtils.sanitizeMessage(rawContent));
        if (content == null && attachmentId == null) throw ApiException.badRequest("Message is empty");
        if (content != null && content.length() > MessageDtos.MAX_CONTENT_LENGTH) {
            throw ApiException.badRequest("Message exceeds " + MessageDtos.MAX_CONTENT_LENGTH + " characters");
        }
        if (clientMessageId == null || !CLIENT_ID.matcher(clientMessageId).matches()) {
            throw ApiException.badRequest("clientMessageId is required (1-64 chars: letters, digits, _ . : -)");
        }

        SendResult existing = findDuplicate(senderId, clientMessageId);
        if (existing != null) return existing;

        long start = System.nanoTime();
        for (int attempt = 1; ; attempt++) {
            try {
                MessageDto dto = persistOnce(senderId, conversationId, roomId, content, clientMessageId, replyToId, attachmentId);
                metrics.persistLatency.recordNanos(System.nanoTime() - start);
                metrics.messagesPersisted.increment();
                return new SendResult(dto, false);
            } catch (DataIntegrityViolationException race) {
                // A concurrent retry with the same idempotency key won; return the stored message.
                SendResult dup = findDuplicate(senderId, clientMessageId);
                if (dup != null) return dup;
                throw race;
            } catch (org.springframework.dao.PessimisticLockingFailureException lockFailure) {
                // Deadlock victim or lock timeout: the transaction was rolled back, so retrying is safe.
                if (attempt >= 3) throw lockFailure;
                metrics.lockRetries.increment();
            }
        }
    }

    private MessageDto persistOnce(long senderId, Long conversationId, Long roomId, String content,
                                   String clientMessageId, Long replyToId, Long attachmentId) {
        return tx.execute(status -> {
                Instant now = Instant.now();
                // Lock order: chat row first (X lock via UPDATE), then the message INSERT. Doing the INSERT first
                // takes a shared FK lock on the chat row and the later UPDATE then deadlocks with a concurrent sender.
                Message m = new Message();
                if (conversationId != null) {
                    if (conversationRepo.touchLastMessage(conversationId, now) == 0) throw ApiException.notFound("Conversation");
                    m.setConversation(conversationRepo.getReferenceById(conversationId));
                } else {
                    if (rooms.touchLastMessage(roomId, now) == 0) throw ApiException.notFound("Room");
                    m.setRoom(rooms.getReferenceById(roomId));
                }
                m.setSender(users.findById(senderId).orElseThrow(() -> ApiException.notFound("User")));
                m.setContent(content);
                m.setClientMessageId(clientMessageId);
                if (replyToId != null) m.setReplyTo(validReplyTarget(replyToId, conversationId, roomId));
                if (attachmentId != null) m.setAttachment(ownAttachment(attachmentId, senderId));
                messages.saveAndFlush(m);
                // The sender has implicitly read everything up to their own message.
                if (conversationId != null) participants.advanceLastRead(conversationId, senderId, m.getId());
                else roomMembers.advanceLastRead(roomId, senderId, m.getId());
                MessageDto out = DtoMapper.message(m);
                events.publishEvent(new MessageCreated(out));
                return out;
            });
    }

    private SendResult findDuplicate(long senderId, String clientMessageId) {
        return readTx.execute(s -> messages.findBySenderIdAndClientMessageId(senderId, clientMessageId)
                .map(m -> {
                    metrics.duplicateSubmissions.increment();
                    return new SendResult(DtoMapper.message(messages.findDetailed(m.getId()).orElseThrow()), true);
                }).orElse(null));
    }

    private Message validReplyTarget(long replyToId, Long conversationId, Long roomId) {
        Message target = messages.findById(replyToId).orElseThrow(() -> ApiException.badRequest("Reply target not found"));
        boolean sameConversation = conversationId != null && target.getConversation() != null
                && target.getConversation().getId().equals(conversationId);
        boolean sameRoom = roomId != null && target.getRoom() != null && target.getRoom().getId().equals(roomId);
        if (!sameConversation && !sameRoom) throw ApiException.badRequest("Reply target is in a different chat");
        return target;
    }

    private Attachment ownAttachment(long attachmentId, long senderId) {
        Attachment a = attachments.findWithUploader(attachmentId).orElseThrow(() -> ApiException.badRequest("Attachment not found"));
        if (!a.getUploader().getId().equals(senderId)) throw ApiException.forbidden("You can only send your own uploads");
        return a;
    }

    // ------------------------------------------------------------------ history & search

    @Transactional(readOnly = true)
    public CursorPage<MessageDto> conversationHistory(long conversationId, long me, Long before, Instant from,
                                                      Instant to, int size) {
        conversations.requireParticipant(conversationId, me);
        int limit = clamp(size);
        List<Message> rows = messages.conversationHistory(conversationId, before == null ? Long.MAX_VALUE : before,
                from == null ? MIN_TIME : from, to == null ? farFuture() : to, PageRequest.of(0, limit + 1));
        return page(rows, limit);
    }

    @Transactional(readOnly = true)
    public CursorPage<MessageDto> roomHistory(long roomId, long me, Long before, Instant from, Instant to, int size) {
        roomService.requireMember(roomId, me);
        int limit = clamp(size);
        List<Message> rows = messages.roomHistory(roomId, before == null ? Long.MAX_VALUE : before,
                from == null ? MIN_TIME : from, to == null ? farFuture() : to, PageRequest.of(0, limit + 1));
        return page(rows, limit);
    }

    @Transactional(readOnly = true)
    public PageResponse<MessageDto> search(long me, String q, Long conversationId, Long roomId,
                                           Instant from, Instant to, int page, int size) {
        String term = TextUtils.trimToNull(q);
        if (term == null || term.length() < 2) throw ApiException.badRequest("Search text must be at least 2 characters");
        if (conversationId != null) conversations.requireParticipant(conversationId, me);
        if (roomId != null) roomService.requireMember(roomId, me);
        return PageResponse.of(messages.search(me, TextUtils.containsPattern(term), conversationId, roomId,
                from == null ? MIN_TIME : from, to == null ? farFuture() : to,
                PageRequest.of(Math.max(0, page), clamp(size))), DtoMapper::message);
    }

    /** Messages sent to the user that none of their clients has acknowledged yet (replayed on connect). */
    @Transactional(readOnly = true)
    public List<MessageDto> undelivered(long userId, int limit) {
        Instant since = Instant.now().minus(Duration.ofDays(7));
        List<Message> all = new ArrayList<>(messages.undeliveredDirect(userId, since, PageRequest.of(0, limit)));
        all.addAll(messages.undeliveredRoom(userId, since, PageRequest.of(0, limit)));
        return all.stream().sorted(Comparator.comparing(Message::getId)).limit(limit).map(DtoMapper::message).toList();
    }

    @Transactional(readOnly = true)
    public MessageDto get(long messageId, long me) {
        Message m = messages.findDetailed(messageId).orElseThrow(() -> ApiException.notFound("Message"));
        requireAccess(m, me);
        return DtoMapper.message(m);
    }

    // ------------------------------------------------------------------ edit / delete / report

    @Transactional
    public MessageDto edit(long messageId, long me, String newContent) {
        Message m = messages.findDetailed(messageId).orElseThrow(() -> ApiException.notFound("Message"));
        requireAccess(m, me);
        if (!m.getSender().getId().equals(me)) throw ApiException.forbidden("You can only edit your own messages");
        if (m.isDeleted()) throw new ApiException(HttpStatus.GONE, "MESSAGE_DELETED", "Deleted messages cannot be edited");
        String content = TextUtils.trimToNull(TextUtils.sanitizeMessage(newContent));
        if (content == null) throw ApiException.badRequest("Message is empty");
        if (content.length() > MessageDtos.MAX_CONTENT_LENGTH) throw ApiException.badRequest("Message is too long");
        if (content.equals(m.getContent())) return DtoMapper.message(m);
        if (m.getEditCount() == 0) m.setOriginalContent(m.getContent());
        m.setContent(content);
        m.setEditCount(m.getEditCount() + 1);
        m.setEditedAt(Instant.now());
        MessageDto dto = DtoMapper.message(m);
        events.publishEvent(new MessageChanged("MESSAGE_EDITED", dto));
        return dto;
    }

    /**
     * Soft delete. Allowed for: the sender; a room OWNER/ADMIN for messages in their room (moderation);
     * a platform admin. Deleting twice is a no-op.
     */
    @Transactional
    public MessageDto delete(long messageId, long me, boolean platformAdmin) {
        Message m = messages.findDetailed(messageId).orElseThrow(() -> ApiException.notFound("Message"));
        if (!platformAdmin) requireAccess(m, me);
        if (m.isDeleted()) return DtoMapper.message(m);
        boolean own = m.getSender().getId().equals(me);
        boolean moderator = m.getRoom() != null && isModerator(m.getRoom().getId(), me);
        if (!own && !moderator && !platformAdmin) {
            throw ApiException.forbidden("You can only delete your own messages");
        }
        m.setDeletedAt(Instant.now());
        m.setDeletedById(me);
        MessageDto dto = DtoMapper.message(m);
        events.publishEvent(new MessageChanged("MESSAGE_DELETED", dto));
        return dto;
    }

    @Transactional
    public void report(long messageId, long me, String reason) {
        Message m = messages.findById(messageId).orElseThrow(() -> ApiException.notFound("Message"));
        requireAccess(m, me);
        if (m.getSender().getId().equals(me)) throw ApiException.badRequest("You cannot report your own message");
        if (reports.existsByMessageIdAndReporterId(messageId, me)) {
            throw ApiException.conflict("You already reported this message");
        }
        MessageReport r = new MessageReport();
        r.setMessage(m);
        r.setReporter(users.getReferenceById(me));
        r.setReason(reason.strip());
        reports.save(r);
    }

    // ------------------------------------------------------------------ access

    public void requireAccess(Message m, long userId) {
        if (m.getConversation() != null) conversations.requireParticipant(m.getConversation().getId(), userId);
        else roomService.requireMember(m.getRoom().getId(), userId);
    }

    public boolean canAccess(Message m, long userId) {
        return m.getConversation() != null
                ? conversations.isParticipant(m.getConversation().getId(), userId)
                : roomService.isMember(m.getRoom().getId(), userId);
    }

    private boolean isModerator(long roomId, long userId) {
        RoomRole role = roomService.roleOf(roomId, userId);
        return role != null && role.canModerate();
    }

    private static CursorPage<MessageDto> page(List<Message> rows, int limit) {
        boolean hasMore = rows.size() > limit;
        List<Message> slice = hasMore ? rows.subList(0, limit) : rows;
        List<MessageDto> items = slice.stream().map(DtoMapper::message).toList();
        Long next = hasMore && !slice.isEmpty() ? slice.get(slice.size() - 1).getId() : null;
        return new CursorPage<>(items, next, hasMore);
    }

    private static int clamp(int size) {
        return Math.max(1, Math.min(size, 100));
    }

    private static Instant farFuture() {
        return Instant.now().plus(Duration.ofDays(1));
    }
}
