package com.chatflow.controller;

import com.chatflow.dto.ApiResponse;
import com.chatflow.dto.CursorPage;
import com.chatflow.dto.MessageDtos.MessageDto;
import com.chatflow.dto.MessageDtos.SendMessageRequest;
import com.chatflow.dto.PageResponse;
import com.chatflow.dto.RoomDtos.AddMemberRequest;
import com.chatflow.dto.RoomDtos.CreateRoomRequest;
import com.chatflow.dto.RoomDtos.RoomDto;
import com.chatflow.dto.RoomDtos.RoomMemberDto;
import com.chatflow.dto.RoomDtos.UpdateMemberRoleRequest;
import com.chatflow.dto.RoomDtos.UpdateRoomRequest;
import com.chatflow.security.ChatUserPrincipal;
import com.chatflow.service.MessageService;
import com.chatflow.service.RoomService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;

@RestController
@RequestMapping("/api/rooms")
@Validated
public class RoomController {

    private final RoomService rooms;
    private final MessageService messages;

    public RoomController(RoomService rooms, MessageService messages) {
        this.rooms = rooms;
        this.messages = messages;
    }

    @PostMapping
    public ResponseEntity<ApiResponse<RoomDto>> create(@AuthenticationPrincipal ChatUserPrincipal me,
                                                       @Valid @RequestBody CreateRoomRequest req) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.ok(rooms.create(me.getId(), req)));
    }

    /** scope=mine: rooms I belong to; scope=all (default): public rooms + my private rooms, searchable. */
    @GetMapping
    public ApiResponse<?> list(@AuthenticationPrincipal ChatUserPrincipal me,
                               @RequestParam(defaultValue = "all") String scope,
                               @RequestParam(required = false) String q,
                               @RequestParam(defaultValue = "0") @Min(0) int page,
                               @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        if ("mine".equalsIgnoreCase(scope)) return ApiResponse.ok(rooms.myRooms(me.getId()));
        PageResponse<RoomDto> result = rooms.discover(me.getId(), q, page, size);
        return ApiResponse.ok(result);
    }

    @GetMapping("/{id}")
    public ApiResponse<RoomDto> get(@AuthenticationPrincipal ChatUserPrincipal me, @PathVariable long id) {
        return ApiResponse.ok(rooms.get(id, me.getId()));
    }

    @PutMapping("/{id}")
    public ApiResponse<RoomDto> update(@AuthenticationPrincipal ChatUserPrincipal me, @PathVariable long id,
                                       @Valid @RequestBody UpdateRoomRequest req) {
        return ApiResponse.ok(rooms.update(id, me.getId(), req));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@AuthenticationPrincipal ChatUserPrincipal me, @PathVariable long id) {
        rooms.delete(id, me.getId(), me.isAdmin());
        return ApiResponse.ok();
    }

    @PostMapping("/{id}/join")
    public ApiResponse<RoomDto> join(@AuthenticationPrincipal ChatUserPrincipal me, @PathVariable long id) {
        return ApiResponse.ok(rooms.join(id, me.getId()));
    }

    @PostMapping("/{id}/leave")
    public ApiResponse<Void> leave(@AuthenticationPrincipal ChatUserPrincipal me, @PathVariable long id) {
        rooms.leave(id, me.getId());
        return ApiResponse.ok();
    }

    @GetMapping("/{id}/members")
    public ApiResponse<List<RoomMemberDto>> members(@AuthenticationPrincipal ChatUserPrincipal me, @PathVariable long id) {
        return ApiResponse.ok(rooms.listMembers(id, me.getId()));
    }

    @PostMapping("/{id}/members")
    public ApiResponse<RoomMemberDto> addMember(@AuthenticationPrincipal ChatUserPrincipal me, @PathVariable long id,
                                                @Valid @RequestBody AddMemberRequest req) {
        return ApiResponse.ok(rooms.addMember(id, me.getId(), req.userId()));
    }

    @DeleteMapping("/{id}/members/{userId}")
    public ApiResponse<Void> removeMember(@AuthenticationPrincipal ChatUserPrincipal me, @PathVariable long id,
                                          @PathVariable long userId) {
        rooms.removeMember(id, me.getId(), userId);
        return ApiResponse.ok();
    }

    @PutMapping("/{id}/members/{userId}/role")
    public ApiResponse<Void> updateRole(@AuthenticationPrincipal ChatUserPrincipal me, @PathVariable long id,
                                        @PathVariable long userId, @Valid @RequestBody UpdateMemberRoleRequest req) {
        rooms.updateRole(id, me.getId(), userId, req.role());
        return ApiResponse.ok();
    }

    @GetMapping("/{id}/messages")
    public ApiResponse<CursorPage<MessageDto>> history(
            @AuthenticationPrincipal ChatUserPrincipal me, @PathVariable long id,
            @RequestParam(required = false) Long before,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(defaultValue = "50") @Min(1) @Max(100) int size) {
        return ApiResponse.ok(messages.roomHistory(id, me.getId(), before, from, to, size));
    }

    @PostMapping("/{id}/messages")
    public ResponseEntity<ApiResponse<MessageDto>> send(@AuthenticationPrincipal ChatUserPrincipal me,
                                                        @PathVariable long id,
                                                        @Valid @RequestBody SendMessageRequest req) {
        var result = messages.sendToRoom(me.getId(), id, req.content(), req.clientMessageId(),
                req.replyToId(), req.attachmentId());
        return ResponseEntity.status(result.duplicate() ? HttpStatus.OK : HttpStatus.CREATED)
                .body(ApiResponse.ok(result.message()));
    }

    @GetMapping("/{id}/media")
    public ApiResponse<List<MessageDto>> media(@AuthenticationPrincipal ChatUserPrincipal me, @PathVariable long id,
                                               @RequestParam(defaultValue = "30") @Min(1) @Max(100) int limit) {
        return ApiResponse.ok(rooms.media(id, me.getId(), limit));
    }
}
