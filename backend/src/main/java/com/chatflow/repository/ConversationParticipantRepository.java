package com.chatflow.repository;

import com.chatflow.entity.ConversationParticipant;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ConversationParticipantRepository extends JpaRepository<ConversationParticipant, Long> {

    boolean existsByConversationIdAndUserId(Long conversationId, Long userId);

    Optional<ConversationParticipant> findByConversationIdAndUserId(Long conversationId, Long userId);

    @Query("select p.user.id from ConversationParticipant p where p.conversation.id = :cid")
    List<Long> findUserIds(@Param("cid") long conversationId);

    /** The current user's participations, most recently active conversation first. */
    @Query("""
            select p from ConversationParticipant p join fetch p.conversation c
            where p.user.id = :uid
            order by c.lastMessageAt desc nulls last, c.id desc
            """)
    List<ConversationParticipant> findForUser(@Param("uid") long userId);

    /** The "other side" of each of the given conversations. */
    @Query("""
            select p from ConversationParticipant p join fetch p.user
            where p.conversation.id in :ids and p.user.id <> :uid
            """)
    List<ConversationParticipant> findOthers(@Param("ids") Collection<Long> conversationIds, @Param("uid") long userId);

    /** Distinct user ids that share a conversation with the given user. */
    @Query("""
            select distinct p2.user.id from ConversationParticipant p1, ConversationParticipant p2
            where p1.user.id = :uid and p2.conversation.id = p1.conversation.id and p2.user.id <> :uid
            """)
    List<Long> findContactIds(@Param("uid") long userId);

    @Modifying
    @Query("""
            update ConversationParticipant p set p.lastReadMessageId = :mid
            where p.conversation.id = :cid and p.user.id = :uid and p.lastReadMessageId < :mid
            """)
    int advanceLastRead(@Param("cid") long conversationId, @Param("uid") long userId, @Param("mid") long messageId);
}
