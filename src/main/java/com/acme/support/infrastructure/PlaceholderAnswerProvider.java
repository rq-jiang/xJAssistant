package com.acme.support.infrastructure;

import com.acme.support.access.AccessScope;
import com.acme.support.application.AnswerProvider;
import com.acme.support.domain.ChatMessage;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import java.util.List;

@Component
@ConditionalOnProperty(name = "app.rag.enabled", havingValue = "false", matchIfMissing = true)
public class PlaceholderAnswerProvider implements AnswerProvider {
    public AnswerResult answer(String question, List<ChatMessage> conversation, AccessScope scope) {
        return new AnswerResult("收到你的问题：“" + question + "”。智能知识问答当前未启用。", java.util.List.of());
    }
}
