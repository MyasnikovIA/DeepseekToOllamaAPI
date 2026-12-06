package ru.miacomsoft.api.anthropic;

import org.json.JSONArray;
import ru.miacomsoft.api.utils.SseWriter;

import java.util.List;

/**
 * Интерфейс для извлечения директив (команд) из ответа LLM.
 * Реализации находятся в пакетах конкретных протоколов (anthropic, hermes).
 */
public interface LlmDirectiveExtractor {

    List<LlmFetchDirective> extract(StringBuilder answerBuilder, String thinking, JSONArray nativeToolCalls, SseWriter sse);
}