package com.chatflow.controller;

import com.chatflow.dto.ApiResponse;
import com.chatflow.dto.ConversationDtos.ConversationDto;
import com.chatflow.dto.ConversationDtos.CreateConversationRequest;
import com.chatflow.dto.CursorPage;
import com.chatflow.dto.MessageDtos.MessageDto;
import com.chatflow.dto.MessageDtos.SendMessageRequest;
import com.chatflow.security.ChatUserPrincipal;
import com.chatflow.service.ConversationService;
import com.chatflow.service.MessageService;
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
@RequestMapping("/api/conversations")
@Validated
public class ConversationController {

    private final ConversationService conversations;
    private final MessageService messages;

    public ConversationController(ConversationService conversations, MessageService messages) {
        this.conversations = conversations;
        this.messages = messages;
    }

    /** Opens (or returns the existing) direct conversation with another user. */
    @PostMapping
    public ResponseEntity<ApiResponse<ConversationDto>> create(@AuthenticationPrincipal ChatUserPrincipal me,
                                                               @Valid @RequestBody CreateConversationRequest req) {
        long id = conversations.getOrCreateDirect(me.getId(), req.userId());
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.ok(conversations.get(id, me.getId())));
    }

    @GetMapping
    public ApiResponse<List<ConversationDto>> list(@AuthenticationPrincipal ChatUserPrincipal me) {
        return ApiResponse.ok(conversations.listForUser(me.getId()));
    }

    @GetMapping("/{id}")
    public ApiResponse<ConversationDto> get(@AuthenticationPrincipal ChatUserPrincipal me, @PathVariable long id) {
        return ApiResponse.ok(conversations.get(id, me.getId()));
    }

    /** History, newest first. Pass {@code nextCursor} as {@code before} for older pages. */
    @GetMapping("/{id}/messages")
    public ApiResponse<CursorPage<MessageDto>> history(
            @AuthenticationPrincipal ChatUserPrincipal me, @PathVariable long id,
            @RequestParam(required = false) Long before,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(defaultValue = "50") @Min(1) @Max(100) int size) {
        return ApiResponse.ok(messages.conversationHistory(id, me.getId(), before, from, to, size));
    }

    /** REST fallback for sending (Postman / clients without WebSocket). Same pipeline as the socket. */
    @PostMapping("/{id}/messages")
    public ResponseEntity<ApiResponse<MessageDto>> send(@AuthenticationPrincipal ChatUserPrincipal me,
                                                        @PathVariable long id,
                                                        @Valid @RequestBody SendMessageRequest req) {
        var result = messages.sendToConversation(me.getId(), id, req.content(), req.clientMessageId(),
                req.replyToId(), req.attachmentId());
        return ResponseEntity.status(result.duplicate() ? HttpStatus.OK : HttpStatus.CREATED)
                .body(ApiResponse.ok(result.message()));
    }

    @GetMapping("/{id}/media")
    public ApiResponse<List<MessageDto>> media(@AuthenticationPrincipal ChatUserPrincipal me, @PathVariable long id,
                                               @RequestParam(defaultValue = "30") @Min(1) @Max(100) int limit) {
        return ApiResponse.ok(conversations.media(id, me.getId(), limit));
    }
}
