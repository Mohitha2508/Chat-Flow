package com.chatflow.controller;

import com.chatflow.dto.ApiResponse;
import com.chatflow.dto.MessageDtos.DeliveredRequest;
import com.chatflow.dto.MessageDtos.EditMessageRequest;
import com.chatflow.dto.MessageDtos.MessageDto;
import com.chatflow.dto.MessageDtos.ReceiptDto;
import com.chatflow.dto.MessageDtos.ReportRequest;
import com.chatflow.dto.PageResponse;
import com.chatflow.security.ChatUserPrincipal;
import com.chatflow.service.MessageService;
import com.chatflow.service.ReceiptService;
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
import java.util.Map;

@RestController
@RequestMapping("/api/messages")
@Validated
public class MessageController {

    private final MessageService messages;
    private final ReceiptService receipts;

    public MessageController(MessageService messages, ReceiptService receipts) {
        this.messages = messages;
        this.receipts = receipts;
    }

    @GetMapping("/search")
    public ApiResponse<PageResponse<MessageDto>> search(
            @AuthenticationPrincipal ChatUserPrincipal me,
            @RequestParam String q,
            @RequestParam(required = false) Long conversationId,
            @RequestParam(required = false) Long roomId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return ApiResponse.ok(messages.search(me.getId(), q, conversationId, roomId, from, to, page, size));
    }

    @GetMapping("/{id}")
    public ApiResponse<MessageDto> get(@AuthenticationPrincipal ChatUserPrincipal me, @PathVariable long id) {
        return ApiResponse.ok(messages.get(id, me.getId()));
    }

    @PutMapping("/{id}")
    public ApiResponse<MessageDto> edit(@AuthenticationPrincipal ChatUserPrincipal me, @PathVariable long id,
                                        @Valid @RequestBody EditMessageRequest req) {
        return ApiResponse.ok(messages.edit(id, me.getId(), req.content()));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<MessageDto> delete(@AuthenticationPrincipal ChatUserPrincipal me, @PathVariable long id) {
        return ApiResponse.ok(messages.delete(id, me.getId(), me.isAdmin()));
    }

    /** Marks this message and everything before it in the same chat as read. */
    @PostMapping("/{id}/read")
    public ApiResponse<Map<String, Object>> read(@AuthenticationPrincipal ChatUserPrincipal me, @PathVariable long id) {
        return ApiResponse.ok(receipts.markReadUpTo(me.getId(), id));
    }

    @PostMapping("/delivered")
    public ApiResponse<Map<String, Integer>> delivered(@AuthenticationPrincipal ChatUserPrincipal me,
                                                       @Valid @RequestBody DeliveredRequest req) {
        return ApiResponse.ok(Map.of("acknowledged", receipts.markDelivered(me.getId(), req.messageIds())));
    }

    @GetMapping("/{id}/receipts")
    public ApiResponse<List<ReceiptDto>> receipts(@AuthenticationPrincipal ChatUserPrincipal me, @PathVariable long id) {
        return ApiResponse.ok(receipts.receiptsFor(id, me.getId()));
    }

    @PostMapping("/{id}/report")
    public ResponseEntity<ApiResponse<Void>> report(@AuthenticationPrincipal ChatUserPrincipal me, @PathVariable long id,
                                                    @Valid @RequestBody ReportRequest req) {
        messages.report(id, me.getId(), req.reason());
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.ok());
    }
}
