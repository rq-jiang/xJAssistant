package com.acme.support.application;

import com.acme.support.auth.AuthService;
import com.acme.support.knowledge.application.KnowledgeAdminService;
import org.springframework.dao.*;
import org.springframework.web.client.*;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import java.time.Instant;
import java.util.concurrent.RejectedExecutionException;

public record Failure(int status, String code, String message, boolean retryable) {
    public record Body(String code, String message, boolean retryable, String traceId, Instant timestamp) {}
    public Body body(String traceId) { return new Body(code, message, retryable, traceId, Instant.now()); }

    public static Failure classify(Throwable ex) {
        if (Thread.currentThread().isInterrupted())
            return new Failure(499,"CHAT_CANCELLED","回答已中止。",true);
        if (ex instanceof com.acme.support.access.AccessService.Denied denied)
            return switch (denied.status) {
                case 403 -> new Failure(403,"ACCESS_DENIED","无权执行该操作。",false);
                case 404 -> new Failure(404,"ACCESS_NOT_FOUND","授权对象不存在。",false);
                case 409 -> new Failure(409,"ACCESS_CONFLICT","授权已更新，请刷新后重试。",false);
                default -> new Failure(400,"ACCESS_INVALID","请检查授权配置。",false);
            };
        if (ex instanceof AuthService.AuthException)
            return new Failure(401, "AUTHENTICATION_FAILED", ex.getMessage(), false);
        if (ex instanceof KnowledgeAdminService.KnowledgeInputException)
            return new Failure(400, "INVALID_KNOWLEDGE_INPUT", ex.getMessage(), false);
        if (ex instanceof KnowledgeAdminService.KnowledgeNotFoundException)
            return new Failure(404, "KNOWLEDGE_NOT_FOUND", ex.getMessage(), false);
        if (ex instanceof ChatService.SessionNotFoundException)
            return new Failure(404, "SESSION_NOT_FOUND", "找不到此会话，请重新选择。", false);
        if (ex instanceof MaxUploadSizeExceededException)
            return new Failure(413, "FILE_TOO_LARGE", "文件超过上传大小限制。", false);
        if (ex instanceof RejectedExecutionException)
            return new Failure(503, "CHAT_BUSY", "当前咨询人数较多，请稍后重试。", true);
        if (ex instanceof DataIntegrityViolationException)
            return new Failure(409, "DATA_CONFLICT", "数据冲突，请刷新后重试。", false);
        if (ex instanceof DataAccessException || ex instanceof org.springframework.transaction.TransactionException)
            return new Failure(503, "DATABASE_ERROR", "数据服务异常，请稍后重试。", true);
        if (ex instanceof org.springframework.web.bind.MethodArgumentNotValidException validation) {
            if (validation.getBindingResult().hasFieldErrors("content"))
                return new Failure(400,"INVALID_REQUEST","消息不能为空，且不能超过 4000 个字符。",false);
            return new Failure(400,"INVALID_REQUEST","请检查输入内容及长度。",false);
        }
        if (ex instanceof ModelFailure model) return model.failure;
        if (ex instanceof java.util.concurrent.CancellationException || ex instanceof java.io.UncheckedIOException)
            return new Failure(499, "CHAT_CANCELLED", "回答已中止。", true);
        if (ex instanceof org.springframework.security.access.AccessDeniedException)
            return new Failure(403, "FORBIDDEN", "没有权限执行此操作。", false);
        if (ex instanceof org.springframework.web.ErrorResponse web) {
            int status=web.getStatusCode().value();
            if (status==404) return new Failure(404, "NOT_FOUND", "请求的资源不存在。", false);
            if (status==405) return new Failure(405, "METHOD_NOT_ALLOWED", "请求方法不支持。", false);
            if (status==415) return new Failure(415, "UNSUPPORTED_MEDIA_TYPE", "请求格式不支持。", false);
            if (status>=400 && status<500) return new Failure(status, "INVALID_REQUEST", "请检查请求参数和格式。", false);
        }
        if (ex instanceof org.springframework.beans.TypeMismatchException ||
            ex instanceof org.springframework.http.converter.HttpMessageNotReadableException)
            return new Failure(400, "INVALID_REQUEST", "请检查请求参数和格式。", false);
        return new Failure(500, "INTERNAL_ERROR", "服务处理失败，请稍后重试。", false);
    }

    public static class ModelFailure extends RuntimeException {
        public final Failure failure;
        public ModelFailure(String stage, String label, RuntimeException cause) {
            super(stage, cause);
            failure=classifyModel(stage, label, cause);
        }
        private static Failure classifyModel(String stage, String label, RuntimeException ex) {
            for (Throwable t=ex; t!=null; t=t.getCause()) {
                if (t instanceof java.net.http.HttpTimeoutException || t instanceof java.net.SocketTimeoutException)
                    return new Failure(504, stage+"_TIMEOUT", label+"超时，请稍后重试。", true);
            }
            if (ex instanceof RestClientResponseException http) {
                int status=http.getStatusCode().value();
                if (status==404) return new Failure(503, stage+"_NOT_FOUND", label+"模型或接口未配置，请联系管理员。", false);
                if (status==504 || status==408) return new Failure(504, stage+"_TIMEOUT", label+"超时，请稍后重试。", true);
                if (status>=400 && status<500 && status!=429)
                    return new Failure(502, stage+"_REJECTED", label+"请求被拒绝，请联系管理员。", false);
            }
            if (ex instanceof ResourceAccessException || ex instanceof RestClientResponseException)
                return new Failure(503, stage+"_UNAVAILABLE", label+"服务暂不可用，请稍后重试。", true);
            return new Failure(502, stage+"_INVALID_RESPONSE", label+"返回的数据不完整，请重试。", true);
        }
    }
}
