package com.chatflow.service;

import com.chatflow.dto.MessageDtos.SendResult;
import com.chatflow.entity.Conversation;
import com.chatflow.entity.Message;
import com.chatflow.entity.User;
import com.chatflow.exception.ApiException;
import com.chatflow.repository.*;
import com.chatflow.service.ChatEvents.MessageCreated;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MessageServiceTest {

    @Mock MessageRepository messages;
    @Mock ConversationRepository conversationRepo;
    @Mock ConversationParticipantRepository participants;
    @Mock ChatRoomRepository rooms;
    @Mock RoomMemberRepository roomMembers;
    @Mock UserRepository users;
    @Mock AttachmentRepository attachments;
    @Mock MessageReportRepository reports;
    @Mock ConversationService conversations;
    @Mock RoomService roomService;
    @Mock ApplicationEventPublisher events;
    @Mock PlatformTransactionManager txm;

    MessageService service;
    User alice;

    @BeforeEach
    void setUp() {
        service = new MessageService(messages, conversationRepo, participants, rooms, roomMembers, users, attachments,
                reports, conversations, roomService, events, new MetricsService(), txm);
        alice = new User();
        alice.setId(1L);
        alice.setUsername("alice");
        alice.setDisplayName("Alice");
        when(users.findById(1L)).thenReturn(Optional.of(alice));
        Conversation c = new Conversation();
        c.setId(10L);
        when(conversationRepo.touchLastMessage(eq(10L), any(Instant.class))).thenReturn(1);
        when(conversationRepo.getReferenceById(10L)).thenReturn(c);
        when(messages.saveAndFlush(any(Message.class))).thenAnswer(inv -> {
            Message m = inv.getArgument(0);
            m.setId(99L);
            m.setCreatedAt(Instant.now());
            return m;
        });
    }

    @Test
    void persistsThenPublishesEventWithServerSideSender() {
        SendResult r = service.sendToConversation(1L, 10L, "  hello  ", "cid-1", null, null);
        assertThat(r.duplicate()).isFalse();
        assertThat(r.message().messageId()).isEqualTo(99L);
        assertThat(r.message().senderId()).isEqualTo(1L);
        assertThat(r.message().content()).isEqualTo("hello");
        assertThat(r.message().status()).isEqualTo("SENT");
        verify(conversations).requireParticipant(10L, 1L);
        verify(messages).saveAndFlush(any());
        verify(events).publishEvent(any(MessageCreated.class));
        verify(participants).advanceLastRead(10L, 1L, 99L);
        // Lock ordering: the chat row is locked (UPDATE) before the message INSERT.
        var order = inOrder(conversationRepo, messages);
        order.verify(conversationRepo).touchLastMessage(eq(10L), any(Instant.class));
        order.verify(messages).saveAndFlush(any());
    }

    @Test
    void deadlockVictimIsRetried() {
        when(messages.saveAndFlush(any(Message.class)))
                .thenThrow(new org.springframework.dao.CannotAcquireLockException("deadlock"))
                .thenAnswer(inv -> {
                    Message m = inv.getArgument(0);
                    m.setId(100L);
                    m.setCreatedAt(Instant.now());
                    return m;
                });
        SendResult r = service.sendToConversation(1L, 10L, "retry me", "cid-retry", null, null);
        assertThat(r.message().messageId()).isEqualTo(100L);
        verify(messages, times(2)).saveAndFlush(any());
    }

    @Test
    void duplicateIdempotencyKeyReturnsExistingMessageWithoutSaving() {
        Message existing = new Message();
        existing.setId(5L);
        existing.setSender(alice);
        existing.setContent("first");
        existing.setCreatedAt(Instant.now());
        when(messages.findBySenderIdAndClientMessageId(1L, "cid-dup")).thenReturn(Optional.of(existing));
        when(messages.findDetailed(5L)).thenReturn(Optional.of(existing));

        SendResult r = service.sendToConversation(1L, 10L, "again", "cid-dup", null, null);
        assertThat(r.duplicate()).isTrue();
        assertThat(r.message().messageId()).isEqualTo(5L);
        verify(messages, never()).saveAndFlush(any());
        verify(events, never()).publishEvent(any());
    }

    @Test
    void rejectsEmptyTooLongOrUnkeyedMessages() {
        assertThatThrownBy(() -> service.sendToConversation(1L, 10L, "   ", "cid", null, null)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> service.sendToConversation(1L, 10L, "x".repeat(4001), "cid", null, null)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> service.sendToConversation(1L, 10L, "hi", null, null, null)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> service.sendToConversation(1L, 10L, "hi", "has spaces", null, null)).isInstanceOf(ApiException.class);
        verify(messages, never()).saveAndFlush(any());
    }

    @Test
    void controlCharactersAreStripped() {
        SendResult r = service.sendToConversation(1L, 10L, "a\u0000b\u0007c\nd", "cid-ctl", null, null);
        assertThat(r.message().content()).isEqualTo("abc\nd");
    }

    @Test
    void unauthorizedSenderNeverReachesTheDatabase() {
        doThrow(ApiException.notFound("Conversation")).when(conversations).requireParticipant(10L, 1L);
        assertThatThrownBy(() -> service.sendToConversation(1L, 10L, "hi", "cid", null, null)).isInstanceOf(ApiException.class);
        verifyNoInteractions(messages);
    }
}
