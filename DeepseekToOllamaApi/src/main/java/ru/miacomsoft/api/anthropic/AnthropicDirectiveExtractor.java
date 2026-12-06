package ru.miacomsoft.api.anthropic;

import org.json.JSONArray;
import ru.miacomsoft.api.utils.SseWriter;

import java.util.List;

/**
 * Извлекает текстовые [FETCH]-директивы из ответа LLM (Anthropic протокол).
 */
public class AnthropicDirectiveExtractor implements LlmDirectiveExtractor {

    @Override
    public List<LlmFetchDirective> extract(StringBuilder answerBuilder, String thinking, JSONArray nativeToolCalls, SseWriter sse) {
        // Anthropic использует только текстовые [FETCH] директивы, нативные tool_calls игнорируются.
        String combined = answerBuilder.toString() + "\n" + thinking;
        return LlmFetchDirective.parse(combined);
    }
}