package com.acme.support.infrastructure;

import com.acme.support.application.AnswerProvider;
import com.acme.support.domain.ChatMessage;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import java.util.List;

@Component
@Profile("!rag")
public class PlaceholderAnswerProvider implements AnswerProvider {
    public String answer(String question, List<ChatMessage> conversation) {
        return "收到你的问题：“" + question + "”。当前问答窗口与会话功能已就绪，知识检索与智能回答将在后续接入。";
    }
}
