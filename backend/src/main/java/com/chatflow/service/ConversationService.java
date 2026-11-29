package com.chatflow.service;

import com.chatflow.dto.ConversationDtos.ConversationDto;
import com.chatflow.dto.MessageDtos.MessageDto;
import com.chatflow.entity.Conversation;
import com.chatflow.entity.ConversationParticipant;
import com.chatflow.entity.User;
import com.chatflow.exception.ApiException;
import com.chatflow.repository.ConversationParticipantRepository;
import com.chatflow.repository.ConversationRepository;
import com.chatflow.repository.MessageRepository;
import com.chatflow.repository.UserRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Direct (one-to-one) conversations. Participants of a direct conversation never change, so the
 * participant set is cached in a ConcurrentHashMap after the first lookup; authorization checks on the
 * hot path (every message and typing event) do not hit the database.
 */
@Service
public class ConversationService {

    private static final int PARTICIPANT_CACHE_LIMIT = 100_000;

    private final ConversationRepository conversations;
    private final ConversationParticipantRepository participants;
    private final UserRepository users;
    private final MessageRepository messages;
    private final DtoMapper mapper;
    private final TransactionTemplate tx;
    private final ConcurrentHashMap<Long, Set<Long>> participantCache = new ConcurrentHashMap<>();

    public ConversationService(ConversationRepository conversations, ConversationParticipantRepository participants,
                               UserRepository users, MessageRepository messages, DtoMapper mapper,
                               PlatformTransactionManager txm) {
        this.conversations = conversations;
        this.participants = participants;
        this.users = users;
        this.messages = messages;
        this.mapper = mapper;
        this.tx = new TransactionTemplate(txm);
    }

    /**
     * Returns the direct conversation between two users, creating it if needed. Creation runs in its
     * own transaction; a concurrent creation is detected through the unique direct_key and resolved by
     * re-reading, so exactly one conversation exists per pair.
     */
    public long getOrCreateDirect(long me, long otherId) {
        if (me == otherId) throw ApiException.badRequest("You cannot start a conversation with yourself");
        String key = Conversation.directKeyFor(me, otherId);
        var existing = conversations.findByDirectKey(key);
        if (existing.isPresent()) return existing.get().getId();
        try {
            Long id = tx.execute(status -> {
                User a = users.findById(me).orElseThrow(() -> ApiException.notFound("User"));
                User b = users.findById(otherId).filter(User::isEnabled).orElseThrow(() -> ApiException.notFound("User"));
                Conversation c = new Conversation();
                c.setDirectKey(key);
                conversations.saveAndFlush(c);
                for (User u : List.of(a, b)) {
                    ConversationParticipant p = new ConversationParticipant();
                    p.setConversation(c);
                    p.setUser(u);
                    participants.save(p);
                }
                return c.getId();
            });
            return id;
        } catch (DataIntegrityViolationException race) {
            return conversations.findByDirectKey(key).orElseThrow(() -> race).getId();
        }
    }

    public Set<Long> participantIds(long conversationId) {
        Set<Long> cached = participantCache.get(conversationId);
        if (cached != null) return cached;
        List<Long> ids = participants.findUserIds(conversationId);
        if (ids.isEmpty()) throw ApiException.notFound("Conversation");
        if (participantCache.size() > PARTICIPANT_CACHE_LIMIT) participantCache.clear();
        Set<Long> set = Set.copyOf(ids);
        participantCache.putIfAbsent(conversationId, set);
        return set;
    }

    public boolean isParticipant(long conversationId, long userId) {
        try {
            return participantIds(conversationId).contains(userId);
        } catch (ApiException notFound) {
            return false;
        }
    }

    /** Throws 404 (not 403) for non-participants so conversation ids cannot be probed. */
    public void requireParticipant(long conversationId, long userId) {
        if (!isParticipant(conversationId, userId)) throw ApiException.notFound("Conversation");
    }

    @Transactional(readOnly = true)
    public List<ConversationDto> listForUser(long me) {
        List<ConversationParticipant> mine = participants.findForUser(me);
        if (mine.isEmpty()) return List.of();
        List<Long> ids = mine.stream().map(p -> p.getConversation().getId()).toList();

        Map<Long, User> others = participants.findOthers(ids, me).stream()
                .collect(Collectors.toMap(p -> p.getConversation().getId(), ConversationParticipant::getUser, (x, y) -> x));
        Map<Long, Long> unread = new HashMap<>();
        for (Object[] row : messages.unreadByConversation(me)) unread.put((Long) row[0], (Long) row[1]);
        Map<Long, MessageDto> last = messages.lastMessagesOfConversations(ids).stream()
                .collect(Collectors.toMap(m -> m.getConversation().getId(), DtoMapper::message, (x, y) -> x));

        return mine.stream()
                .filter(p -> others.containsKey(p.getConversation().getId()))
                .map(p -> {
                    Conversation c = p.getConversation();
                    return new ConversationDto(c.getId(), mapper.user(others.get(c.getId())), last.get(c.getId()),
                            unread.getOrDefault(c.getId(), 0L), c.getLastMessageAt(), c.getCreatedAt());
                }).toList();
    }

    @Transactional(readOnly = true)
    public ConversationDto get(long conversationId, long me) {
        requireParticipant(conversationId, me);
        return listForUser(me).stream().filter(c -> c.id() == conversationId).findFirst()
                .orElseThrow(() -> ApiException.notFound("Conversation"));
    }

    @Transactional(readOnly = true)
    public List<MessageDto> media(long conversationId, long me, int limit) {
        requireParticipant(conversationId, me);
        return messages.conversationMedia(conversationId, org.springframework.data.domain.PageRequest.of(0, limit))
                .stream().map(DtoMapper::message).toList();
    }

}
