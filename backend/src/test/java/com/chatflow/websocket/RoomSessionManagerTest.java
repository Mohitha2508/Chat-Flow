package com.chatflow.websocket;

import com.chatflow.repository.RoomMemberRepository;
import com.chatflow.service.ChatEvents.RoomMembershipChanged;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class RoomSessionManagerTest {

    @Test
    void membershipIsCachedAndInvalidatedOnChange() {
        RoomMemberRepository repo = mock(RoomMemberRepository.class);
        when(repo.findUserIds(5L)).thenReturn(List.of(1L, 2L), List.of(1L, 2L, 3L));
        RoomSessionManager rooms = new RoomSessionManager(repo);

        assertThat(rooms.isMember(5, 2)).isTrue();
        assertThat(rooms.isMember(5, 3)).isFalse();
        verify(repo, times(1)).findUserIds(5L); // second check served from cache

        rooms.onMembershipChanged(new RoomMembershipChanged(5, "r", 3, "u3", "U3", "JOINED", "MEMBER", 3));
        assertThat(rooms.isMember(5, 3)).isTrue();
        verify(repo, times(2)).findUserIds(5L);
    }

    @Test
    void roomsAreIsolated() {
        RoomMemberRepository repo = mock(RoomMemberRepository.class);
        when(repo.findUserIds(1L)).thenReturn(List.of(10L));
        when(repo.findUserIds(2L)).thenReturn(List.of(20L));
        RoomSessionManager rooms = new RoomSessionManager(repo);
        assertThat(rooms.members(1)).containsExactly(10L);
        assertThat(rooms.members(2)).containsExactly(20L);
        assertThat(rooms.isMember(1, 20)).isFalse();
    }
}
