package com.acme.support.application;

import com.acme.support.domain.ChatMessage;
import com.acme.support.domain.AnswerCitation;
import java.util.List;
import java.util.UUID;

/** Extension point for a future RAG-backed answer provider. */
public interface AnswerProvider {
    AnswerResult answer(String question, List<ChatMessage> conversation, UUID tenantId);

    record AnswerResult(String content, List<AnswerCitation> citations) {
        public AnswerResult { citations = citations == null ? List.of() : List.copyOf(citations); }
    }
}
