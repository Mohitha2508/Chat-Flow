package com.chatflow.repository;

import com.chatflow.entity.Message;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface MessageRepository extends JpaRepository<Message, Long> {

    String FETCH = """
            select m from Message m
              join fetch m.sender
              left join fetch m.attachment
              left join fetch m.replyTo rt
              left join fetch rt.sender
            """;

    Optional<Message> findBySenderIdAndClientMessageId(Long senderId, String clientMessageId);

    @Query(FETCH + " where m.id = :id")
    Optional<Message> findDetailed(@Param("id") long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from Message m where m.id = :id")
    Optional<Message> lockById(@Param("id") long id);

    /** Keyset pagination: newest first, strictly older than {@code before}. Uses idx_messages_conversation_id. */
    @Query(FETCH + """
             where m.conversation.id = :cid and m.id < :before
               and m.createdAt >= :from and m.createdAt < :to
             order by m.id desc
            """)
    List<Message> conversationHistory(@Param("cid") long conversationId, @Param("before") long before,
                                      @Param("from") Instant from, @Param("to") Instant to, Pageable pageable);

    @Query(FETCH + """
             where m.room.id = :rid and m.id < :before
               and m.createdAt >= :from and m.createdAt < :to
             order by m.id desc
            """)
    List<Message> roomHistory(@Param("rid") long roomId, @Param("before") long before,
                              @Param("from") Instant from, @Param("to") Instant to, Pageable pageable);

    /** Unread counts for every conversation of the user, in one grouped query. */
    @Query("""
            select m.conversation.id, count(m) from Message m, ConversationParticipant p
            where p.user.id = :uid and m.conversation.id = p.conversation.id
              and m.id > p.lastReadMessageId and m.sender.id <> :uid and m.deletedAt is null
            group by m.conversation.id
            """)
    List<Object[]> unreadByConversation(@Param("uid") long userId);

    @Query("""
            select m.room.id, count(m) from Message m, RoomMember rm
            where rm.user.id = :uid and m.room.id = rm.room.id
              and m.id > rm.lastReadMessageId and m.sender.id <> :uid and m.deletedAt is null
            group by m.room.id
            """)
    List<Object[]> unreadByRoom(@Param("uid") long userId);

    @Query("""
            select m from Message m join fetch m.sender left join fetch m.attachment
            where m.id in (select max(m2.id) from Message m2 where m2.conversation.id in :ids group by m2.conversation.id)
            """)
    List<Message> lastMessagesOfConversations(@Param("ids") Collection<Long> conversationIds);

    @Query("""
            select m from Message m join fetch m.sender left join fetch m.attachment
            where m.id in (select max(m2.id) from Message m2 where m2.room.id in :ids group by m2.room.id)
            """)
    List<Message> lastMessagesOfRooms(@Param("ids") Collection<Long> roomIds);

    /** Messages the user has not yet read in a range, used when a read receipt covers several messages. */
    @Query("""
            select m.id from Message m
            where m.conversation.id = :cid and m.id > :after and m.id <= :upTo and m.sender.id <> :uid
            order by m.id asc
            """)
    List<Long> conversationIdsInRange(@Param("cid") long conversationId, @Param("after") long after,
                                      @Param("upTo") long upTo, @Param("uid") long userId, Pageable pageable);

    @Query("""
            select m.id from Message m
            where m.room.id = :rid and m.id > :after and m.id <= :upTo and m.sender.id <> :uid
            order by m.id asc
            """)
    List<Long> roomIdsInRange(@Param("rid") long roomId, @Param("after") long after,
                              @Param("upTo") long upTo, @Param("uid") long userId, Pageable pageable);

    /**
     * Search restricted to conversations/rooms the user belongs to. {@code q} is a pre-escaped LIKE pattern.
     */
    @Query(value = FETCH + """
             where m.deletedAt is null and lower(m.content) like :q escape '!'
               and m.createdAt >= :from and m.createdAt < :to
               and (:cid is null or m.conversation.id = :cid)
               and (:rid is null or m.room.id = :rid)
               and (m.conversation.id in (select p.conversation.id from ConversationParticipant p where p.user.id = :uid)
                    or m.room.id in (select rm.room.id from RoomMember rm where rm.user.id = :uid))
             order by m.id desc
            """,
            countQuery = """
            select count(m) from Message m
             where m.deletedAt is null and lower(m.content) like :q escape '!'
               and m.createdAt >= :from and m.createdAt < :to
               and (:cid is null or m.conversation.id = :cid)
               and (:rid is null or m.room.id = :rid)
               and (m.conversation.id in (select p.conversation.id from ConversationParticipant p where p.user.id = :uid)
                    or m.room.id in (select rm.room.id from RoomMember rm where rm.user.id = :uid))
            """)
    Page<Message> search(@Param("uid") long userId, @Param("q") String q, @Param("cid") Long conversationId,
                         @Param("rid") Long roomId, @Param("from") Instant from, @Param("to") Instant to,
                         Pageable pageable);

    /** Direct messages sent to the user while offline that no client of theirs has acknowledged. */
    @Query(FETCH + """
             where m.conversation.id in (select p.conversation.id from ConversationParticipant p where p.user.id = :uid)
               and m.sender.id <> :uid and m.deletedAt is null and m.status = com.chatflow.entity.MessageStatus.SENT
               and m.createdAt >= :since
             order by m.id asc
            """)
    List<Message> undeliveredDirect(@Param("uid") long userId, @Param("since") Instant since, Pageable pageable);

    @Query(FETCH + """
             join RoomMember rm on rm.room = m.room and rm.user.id = :uid
             where m.sender.id <> :uid and m.deletedAt is null and m.createdAt >= rm.createdAt
               and m.createdAt >= :since and m.id > rm.lastReadMessageId
               and not exists (select r.id from MessageReceipt r where r.message = m and r.user.id = :uid)
             order by m.id asc
            """)
    List<Message> undeliveredRoom(@Param("uid") long userId, @Param("since") Instant since, Pageable pageable);

    @Query("""
            select m from Message m join fetch m.attachment a join fetch m.sender
            where m.conversation.id = :cid and m.deletedAt is null order by m.id desc
            """)
    List<Message> conversationMedia(@Param("cid") long conversationId, Pageable pageable);

    @Query("""
            select m from Message m join fetch m.attachment a join fetch m.sender
            where m.room.id = :rid and m.deletedAt is null order by m.id desc
            """)
    List<Message> roomMedia(@Param("rid") long roomId, Pageable pageable);

    List<Message> findByAttachmentId(Long attachmentId);

    @Query("select coalesce(max(m.id), 0) from Message m where m.room.id = :rid")
    long maxIdInRoom(@Param("rid") long roomId);

    /** Messages a receipt batch refers to, with the fields needed for authorization (no lazy loading). */
    @Query("""
            select m from Message m join fetch m.sender left join fetch m.conversation left join fetch m.room
            where m.id in :ids
            """)
    List<Message> findForReceipts(@Param("ids") Collection<Long> ids);

    /** Monotonic status raise: a status never moves backwards, and concurrent raises cannot conflict. */
    @org.springframework.data.jpa.repository.Modifying
    @Query("update Message m set m.status = :to where m.id in :ids and m.status in :from")
    int raiseStatus(@Param("ids") Collection<Long> ids, @Param("to") com.chatflow.entity.MessageStatus to,
                    @Param("from") Collection<com.chatflow.entity.MessageStatus> from);

    long countByCreatedAtGreaterThanEqualAndCreatedAtLessThan(Instant from, Instant to);

    long countByDeletedAtIsNotNull();
}
