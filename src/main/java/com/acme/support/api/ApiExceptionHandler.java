package com.acme.support.api;

import com.acme.support.application.ChatService;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import java.time.Instant;

@RestControllerAdvice
public class ApiExceptionHandler {
    @ExceptionHandler(ChatService.SessionNotFoundException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public ApiError notFound(RuntimeException ex) { return new ApiError("SESSION_NOT_FOUND", ex.getMessage(), Instant.now()); }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ApiError badRequest(MethodArgumentNotValidException ex) { return new ApiError("INVALID_REQUEST", "消息不能为空，且不能超过 4000 个字符。", Instant.now()); }

    public record ApiError(String code, String message, Instant timestamp) {}
}
