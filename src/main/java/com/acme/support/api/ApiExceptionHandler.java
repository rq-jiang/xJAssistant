package com.acme.support.api;

import com.acme.support.application.ChatService;
import com.acme.support.auth.AuthService;
import com.acme.support.knowledge.application.KnowledgeAdminService;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import java.time.Instant;

@RestControllerAdvice
public class ApiExceptionHandler {
    @ExceptionHandler(KnowledgeAdminService.KnowledgeNotFoundException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public ApiError knowledgeNotFound(KnowledgeAdminService.KnowledgeNotFoundException ex) { return new ApiError("KNOWLEDGE_NOT_FOUND", ex.getMessage(), Instant.now()); }

    @ExceptionHandler(KnowledgeAdminService.KnowledgeInputException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ApiError knowledgeInput(KnowledgeAdminService.KnowledgeInputException ex) { return new ApiError("INVALID_KNOWLEDGE_INPUT", ex.getMessage(), Instant.now()); }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    @ResponseStatus(HttpStatus.PAYLOAD_TOO_LARGE)
    public ApiError uploadTooLarge(MaxUploadSizeExceededException ex) { return new ApiError("FILE_TOO_LARGE", "文件超过上传大小限制。", Instant.now()); }

    @ExceptionHandler(AuthService.AuthException.class)
    @ResponseStatus(HttpStatus.UNAUTHORIZED)
    public ApiError unauthorized(AuthService.AuthException ex) { return new ApiError("AUTHENTICATION_FAILED", ex.getMessage(), Instant.now()); }

    @ExceptionHandler(ChatService.SessionNotFoundException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public ApiError notFound(RuntimeException ex) { return new ApiError("SESSION_NOT_FOUND", ex.getMessage(), Instant.now()); }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ApiError badRequest(MethodArgumentNotValidException ex) { return new ApiError("INVALID_REQUEST", "消息不能为空，且不能超过 4000 个字符。", Instant.now()); }

    public record ApiError(String code, String message, Instant timestamp) {}
}
