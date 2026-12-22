package com.acme.support.application;

import com.acme.support.access.AccessScope;
import com.acme.support.domain.ChatMessage;
import com.acme.support.domain.AnswerCitation;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/** Extension point for a future RAG-backed answer provider. */
public interface AnswerProvider {
    AnswerResult answer(String question, List<ChatMessage> conversation, AccessScope scope);

    default AnswerResult stream(String question, List<ChatMessage> conversation, AccessScope scope, Consumer<String> onToken) {
        AnswerResult result=answer(question, conversation, scope);
        onToken.accept(result.content());
        return result;
    }

    record AnswerResult(String content, List<AnswerCitation> citations, boolean usesHistory,String suggestion) {
        public AnswerResult(String content,List<AnswerCitation> citations,boolean usesHistory){
            this(content,citations,usesHistory,null);
        }
        public AnswerResult(String content,List<AnswerCitation> citations) { this(content,citations,!citations.isEmpty()); }
        public AnswerResult { citations = citations == null ? List.of() : List.copyOf(citations); }
    }
}
