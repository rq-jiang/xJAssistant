package com.acme.support.application;

import com.acme.support.domain.ChatMessage;
import java.util.List;

/** Extension point for a future RAG-backed answer provider. */
public interface AnswerProvider {
    String answer(String question, List<ChatMessage> conversation);
}
