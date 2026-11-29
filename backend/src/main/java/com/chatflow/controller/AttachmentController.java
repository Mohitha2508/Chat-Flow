package com.chatflow.controller;

import com.chatflow.dto.ApiResponse;
import com.chatflow.dto.MessageDtos.AttachmentDto;
import com.chatflow.security.ChatUserPrincipal;
import com.chatflow.service.AttachmentService;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

/**
 * Files are uploaded over HTTP multipart (max 10 MB). The response carries an attachment id that the client
 * then references in a CHAT_MESSAGE frame; file bytes never go through the WebSocket.
 */
@RestController
@RequestMapping("/api/attachments")
public class AttachmentController {

    private final AttachmentService attachments;

    public AttachmentController(AttachmentService attachments) {
        this.attachments = attachments;
    }

    @PostMapping(value = "/upload", consumes = "multipart/form-data")
    public ResponseEntity<ApiResponse<AttachmentDto>> upload(@AuthenticationPrincipal ChatUserPrincipal me,
                                                             @RequestParam("file") MultipartFile file) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(attachments.toDto(attachments.upload(me.getId(), file))));
    }

    @GetMapping("/{id}/download")
    public ResponseEntity<Resource> download(@AuthenticationPrincipal ChatUserPrincipal me, @PathVariable long id,
                                             @RequestParam(defaultValue = "false") boolean inline) {
        AttachmentService.Download d = attachments.download(id, me.getId(), me.isAdmin());
        return FileResponses.serve(d.attachment(), d.resource(), inline);
    }
}
