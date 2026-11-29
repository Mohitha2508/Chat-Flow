package com.chatflow.service;

import com.chatflow.dto.MessageDtos.MessageDto;
import com.chatflow.dto.PageResponse;
import com.chatflow.dto.RoomDtos.CreateRoomRequest;
import com.chatflow.dto.RoomDtos.RoomDto;
import com.chatflow.dto.RoomDtos.RoomMemberDto;
import com.chatflow.dto.RoomDtos.UpdateRoomRequest;
import com.chatflow.entity.ChatRoom;
import com.chatflow.entity.RoomMember;
import com.chatflow.entity.RoomRole;
import com.chatflow.entity.RoomVisibility;
import com.chatflow.entity.User;
import com.chatflow.exception.ApiException;
import com.chatflow.repository.ChatRoomRepository;
import com.chatflow.repository.MessageRepository;
import com.chatflow.repository.RoomMemberRepository;
import com.chatflow.repository.UserRepository;
import com.chatflow.service.ChatEvents.RoomDeleted;
import com.chatflow.service.ChatEvents.RoomMembershipChanged;
import com.chatflow.util.TextUtils;
import com.chatflow.websocket.PresenceManager;
import com.chatflow.websocket.RoomSessionManager;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Group rooms. Permission model:
 * <ul>
 *   <li>PUBLIC rooms: anyone can discover and join. PRIVATE rooms: only members see them; new members are
 *       added by an owner/admin.</li>
 *   <li>Only members can read history, send, or receive room traffic.</li>
 *   <li>OWNER: everything, incl. delete room, change roles, transfer ownership.</li>
 *   <li>ADMIN: edit room info, add members, remove MEMBERs, moderate (delete) messages.</li>
 *   <li>Platform ADMIN: may delete any room.</li>
 * </ul>
 */
@Service
public class RoomService {

    private final ChatRoomRepository rooms;
    private final RoomMemberRepository members;
    private final UserRepository users;
    private final MessageRepository messages;
    private final RoomSessionManager roomSessions;
    private final PresenceManager presence;
    private final ApplicationEventPublisher events;

    public RoomService(ChatRoomRepository rooms, RoomMemberRepository members, UserRepository users,
                       MessageRepository messages, RoomSessionManager roomSessions, PresenceManager presence,
                       ApplicationEventPublisher events) {
        this.rooms = rooms;
        this.members = members;
        this.users = users;
        this.messages = messages;
        this.roomSessions = roomSessions;
        this.presence = presence;
        this.events = events;
    }

    // ------------------------------------------------------------------ queries

    public boolean isMember(long roomId, long userId) {
        return roomSessions.isMember(roomId, userId);
    }

    /** 404 for non-members of private rooms (no existence leak), 403 for non-members of public rooms. */
    public void requireMember(long roomId, long userId) {
        if (roomSessions.isMember(roomId, userId)) return;
        ChatRoom room = rooms.findActive(roomId).orElseThrow(() -> ApiException.notFound("Room"));
        if (room.getVisibility() == RoomVisibility.PRIVATE) throw ApiException.notFound("Room");
        throw ApiException.forbidden("Join this room to read and send messages");
    }

    @Transactional(readOnly = true)
    public RoomRole roleOf(long roomId, long userId) {
        return members.findByRoomIdAndUserId(roomId, userId).map(RoomMember::getRole).orElse(null);
    }

    @Transactional(readOnly = true)
    public PageResponse<RoomDto> discover(long me, String q, int page, int size) {
        String term = TextUtils.trimToNull(q);
        Page<ChatRoom> result = rooms.discover(me, term == null ? null : TextUtils.containsPattern(term),
                RoomVisibility.PUBLIC, PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "lastMessageAt", "id")));
        Map<Long, RoomMember> mine = myMemberships(me);
        List<RoomDto> items = toDtos(result.getContent(), mine, me);
        return new PageResponse<>(items, result.getNumber(), result.getSize(), result.getTotalElements(),
                result.getTotalPages(), result.hasNext());
    }

    @Transactional(readOnly = true)
    public List<RoomDto> myRooms(long me) {
        List<RoomMember> list = members.findMembershipsOfUser(me);
        Map<Long, RoomMember> mine = list.stream().collect(Collectors.toMap(m -> m.getRoom().getId(), m -> m));
        return toDtos(list.stream().map(RoomMember::getRoom).toList(), mine, me);
    }

    @Transactional(readOnly = true)
    public RoomDto get(long roomId, long me) {
        ChatRoom room = visibleRoom(roomId, me);
        return toDtos(List.of(room), myMemberships(me), me).get(0);
    }

    @Transactional(readOnly = true)
    public List<RoomMemberDto> listMembers(long roomId, long me) {
        visibleRoom(roomId, me);
        return members.findMembers(roomId).stream()
                .sorted((a, b) -> b.getRole().compareTo(a.getRole()))
                .map(m -> new RoomMemberDto(m.getUser().getId(), m.getUser().getUsername(), m.getUser().getDisplayName(),
                        DtoMapper.avatarUrl(m.getUser()), m.getRole().name(), presence.isOnline(m.getUser().getId()),
                        m.getUser().getLastSeenAt(), m.getCreatedAt()))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<MessageDto> media(long roomId, long me, int limit) {
        requireMember(roomId, me);
        return messages.roomMedia(roomId, PageRequest.of(0, limit)).stream().map(DtoMapper::message).toList();
    }

    // ------------------------------------------------------------------ commands

    @Transactional
    public RoomDto create(long me, CreateRoomRequest req) {
        String name = req.name().strip().replaceAll("\\s+", " ");
        if (rooms.existsByNameIgnoreCaseAndDeletedAtIsNull(name)) {
            throw new ApiException(HttpStatus.CONFLICT, "ROOM_EXISTS", "A room with that name already exists");
        }
        User owner = users.findById(me).orElseThrow(() -> ApiException.notFound("User"));
        ChatRoom room = new ChatRoom();
        room.setName(name);
        room.setDescription(TextUtils.trimToNull(req.description()));
        room.setVisibility(req.visibility() == null ? RoomVisibility.PUBLIC : req.visibility());
        room.setOwner(owner);
        try {
            rooms.saveAndFlush(room);
        } catch (DataIntegrityViolationException e) {
            throw new ApiException(HttpStatus.CONFLICT, "ROOM_EXISTS", "A room with that name already exists");
        }
        RoomMember m = new RoomMember();
        m.setRoom(room);
        m.setUser(owner);
        m.setRole(RoomRole.OWNER);
        members.save(m);
        events.publishEvent(membership(room, owner, "JOINED", RoomRole.OWNER, me));
        return toDtos(List.of(room), Map.of(room.getId(), m), me).get(0);
    }

    @Transactional
    public RoomDto update(long roomId, long me, UpdateRoomRequest req) {
        ChatRoom room = activeRoom(roomId);
        requireRole(roomId, me, RoomRole.ADMIN);
        if (req.description() != null) room.setDescription(TextUtils.trimToNull(req.description()));
        if (req.visibility() != null) room.setVisibility(req.visibility());
        return toDtos(List.of(room), myMemberships(me), me).get(0);
    }

    @Transactional
    public void delete(long roomId, long me, boolean platformAdmin) {
        ChatRoom room = activeRoom(roomId);
        if (!platformAdmin) requireRole(roomId, me, RoomRole.OWNER);
        List<Long> memberIds = members.findUserIds(roomId);
        room.setDeletedAt(Instant.now());
        // Free the unique name so it can be reused; the history remains attached to the room id.
        room.setName(TextUtils.snippet(room.getName(), 40) + "#deleted-" + room.getId());
        events.publishEvent(new RoomDeleted(roomId, room.getName(), memberIds, me));
    }

    @Transactional
    public RoomDto join(long roomId, long me) {
        ChatRoom room = activeRoom(roomId);
        var existing = members.findByRoomIdAndUserId(roomId, me);
        if (existing.isPresent()) return toDtos(List.of(room), Map.of(roomId, existing.get()), me).get(0);
        if (room.getVisibility() == RoomVisibility.PRIVATE) throw ApiException.notFound("Room");
        User user = users.findById(me).orElseThrow(() -> ApiException.notFound("User"));
        RoomMember m = addMemberRow(room, user, RoomRole.MEMBER);
        events.publishEvent(membership(room, user, "JOINED", RoomRole.MEMBER, me));
        return toDtos(List.of(room), Map.of(roomId, m), me).get(0);
    }

    @Transactional
    public void leave(long roomId, long me) {
        ChatRoom room = activeRoom(roomId);
        RoomMember m = members.findByRoomIdAndUserId(roomId, me)
                .orElseThrow(() -> ApiException.badRequest("You are not a member of this room"));
        if (m.getRole() == RoomRole.OWNER) {
            throw new ApiException(HttpStatus.CONFLICT, "OWNER_CANNOT_LEAVE",
                    "Transfer ownership or delete the room before leaving");
        }
        members.delete(m);
        events.publishEvent(membership(room, m.getUser(), "LEFT", m.getRole(), me));
    }

    @Transactional
    public RoomMemberDto addMember(long roomId, long me, long userId) {
        ChatRoom room = activeRoom(roomId);
        requireRole(roomId, me, RoomRole.ADMIN);
        User user = users.findById(userId).filter(User::isEnabled).orElseThrow(() -> ApiException.notFound("User"));
        RoomMember m = members.findByRoomIdAndUserId(roomId, userId).orElse(null);
        if (m == null) {
            m = addMemberRow(room, user, RoomRole.MEMBER);
            events.publishEvent(membership(room, user, "ADDED", RoomRole.MEMBER, me));
        }
        return new RoomMemberDto(user.getId(), user.getUsername(), user.getDisplayName(), DtoMapper.avatarUrl(user),
                m.getRole().name(), presence.isOnline(user.getId()), user.getLastSeenAt(), m.getCreatedAt());
    }

    @Transactional
    public void removeMember(long roomId, long me, long userId) {
        ChatRoom room = activeRoom(roomId);
        if (me == userId) {
            leave(roomId, me);
            return;
        }
        RoomRole actor = requireRole(roomId, me, RoomRole.ADMIN);
        RoomMember target = members.findByRoomIdAndUserId(roomId, userId)
                .orElseThrow(() -> ApiException.notFound("Member"));
        if (target.getRole() == RoomRole.OWNER || (actor == RoomRole.ADMIN && target.getRole() != RoomRole.MEMBER)) {
            throw ApiException.forbidden("You cannot remove a member with an equal or higher role");
        }
        members.delete(target);
        events.publishEvent(membership(room, target.getUser(), "REMOVED", target.getRole(), me));
    }

    @Transactional
    public void updateRole(long roomId, long me, long userId, RoomRole role) {
        ChatRoom room = activeRoom(roomId);
        requireRole(roomId, me, RoomRole.OWNER);
        if (me == userId) throw ApiException.badRequest("Transfer ownership to another member instead");
        RoomMember target = members.findByRoomIdAndUserId(roomId, userId)
                .orElseThrow(() -> ApiException.notFound("Member"));
        if (role == RoomRole.OWNER) {
            RoomMember current = members.findByRoomIdAndUserId(roomId, me).orElseThrow();
            current.setRole(RoomRole.ADMIN);
            room.setOwner(target.getUser());
            events.publishEvent(membership(room, current.getUser(), "ROLE_CHANGED", RoomRole.ADMIN, me));
        }
        target.setRole(role);
        events.publishEvent(membership(room, target.getUser(), "ROLE_CHANGED", role, me));
    }

    // ------------------------------------------------------------------ helpers

    private RoomMember addMemberRow(ChatRoom room, User user, RoomRole role) {
        RoomMember m = new RoomMember();
        m.setRoom(room);
        m.setUser(user);
        m.setRole(role);
        // New members start "caught up" so old history does not show up as unread.
        m.setLastReadMessageId(messages.maxIdInRoom(room.getId()));
        try {
            return members.saveAndFlush(m);
        } catch (DataIntegrityViolationException e) {
            throw ApiException.conflict("Already a member");
        }
    }

    private ChatRoom activeRoom(long roomId) {
        return rooms.findActive(roomId).orElseThrow(() -> ApiException.notFound("Room"));
    }

    private ChatRoom visibleRoom(long roomId, long me) {
        ChatRoom room = activeRoom(roomId);
        if (room.getVisibility() == RoomVisibility.PRIVATE && !members.existsByRoomIdAndUserId(roomId, me)) {
            throw ApiException.notFound("Room");
        }
        return room;
    }

    private RoomRole requireRole(long roomId, long me, RoomRole minimum) {
        RoomRole role = roleOf(roomId, me);
        if (role == null) throw ApiException.forbidden("You are not a member of this room");
        if (role.compareTo(minimum) < 0) throw ApiException.forbidden("Insufficient room permissions");
        return role;
    }

    private Map<Long, RoomMember> myMemberships(long me) {
        return members.findMembershipsOfUser(me).stream()
                .collect(Collectors.toMap(m -> m.getRoom().getId(), m -> m));
    }

    private List<RoomDto> toDtos(Collection<ChatRoom> list, Map<Long, RoomMember> mine, long me) {
        if (list.isEmpty()) return List.of();
        List<Long> ids = list.stream().map(ChatRoom::getId).toList();
        Map<Long, Long> counts = new HashMap<>();
        for (Object[] row : members.countMembers(ids)) counts.put((Long) row[0], (Long) row[1]);
        Map<Long, Long> unread = new HashMap<>();
        for (Object[] row : messages.unreadByRoom(me)) unread.put((Long) row[0], (Long) row[1]);
        List<Long> joinedIds = ids.stream().filter(mine::containsKey).toList();
        Map<Long, MessageDto> last = joinedIds.isEmpty() ? Map.of() : messages.lastMessagesOfRooms(joinedIds).stream()
                .collect(Collectors.toMap(m -> m.getRoom().getId(), DtoMapper::message, (x, y) -> x));
        return list.stream().map(r -> {
            RoomMember m = mine.get(r.getId());
            return new RoomDto(r.getId(), r.getName(), r.getDescription(), r.getVisibility().name(),
                    r.getOwner().getId(), r.getOwner().getDisplayName(), counts.getOrDefault(r.getId(), 0L),
                    m != null, m != null ? m.getRole().name() : null,
                    m != null ? unread.getOrDefault(r.getId(), 0L) : 0L,
                    last.get(r.getId()), r.getLastMessageAt(), r.getCreatedAt());
        }).toList();
    }

    private static RoomMembershipChanged membership(ChatRoom room, User user, String action, RoomRole role, long actor) {
        return new RoomMembershipChanged(room.getId(), room.getName(), user.getId(), user.getUsername(),
                user.getDisplayName(), action, role.name(), actor);
    }
}
