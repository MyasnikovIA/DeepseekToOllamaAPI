package ru.miacomsoft.api.hermes;

import org.json.JSONArray;
import ru.miacomsoft.api.anthropic.LlmDirectiveExtractor;
import ru.miacomsoft.api.anthropic.LlmFetchDirective;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;
import ru.miacomsoft.api.utils.SseWriter;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Извлекает команды из ответа LLM (Hermes протокол).
 * Поддерживает: нативные tool_calls, текстовые JSON-вызовы (включая <think>).
 */
public class HermesDirectiveExtractor implements LlmDirectiveExtractor {

    @Override
    public List<LlmFetchDirective> extract(StringBuilder answerBuilder, String thinking, JSONArray nativeToolCalls, SseWriter sse) {
        // 1. Ищем tool-call'ы в блоке <think>
        List<LlmToolCall> thinkTools = LlmToolCall.parseText(thinking);

        // 2. Fallback от EMPTY_RESPONSE: если контента нет, но есть мысли,
        // и в мыслях НЕТ вызова инструментов, выводим мысли как ответ.
        if (answerBuilder.toString().trim().isEmpty() && !thinking.trim().isEmpty() &&
                (nativeToolCalls == null || nativeToolCalls.isEmpty()) && thinkTools.isEmpty()) {
            String fallbackText = "\n\n*(Model generated only thinking process, here it is:)*\n\n" + thinking;
            if (sse != null) sse.textDelta(fallbackText);
            answerBuilder.append(thinking);
        }

        String combinedForParse = answerBuilder.toString() + "\n" + thinking;
        List<LlmFetchDirective> directives = new ArrayList<>();
        Set<String> seenDirs = new HashSet<>();

        // 3. Добавляем текстовые tool-call'ы (с дедупликацией)
        List<LlmToolCall> textTools = LlmToolCall.parseText(combinedForParse);
        for (LlmToolCall tc : textTools) {
            String dir = tc.toDirective();
            if (dir != null && seenDirs.add(dir)) {
                directives.add(LlmFetchDirective.of(dir));
                Log.info(LogSubsystem.MSG, "text tool-call parsed: " + tc.name + " -> " + dir);
            }
        }

        // 4. Добавляем нативные tool-call'ы
        if (nativeToolCalls != null) {
            List<LlmToolCall> nativeTools = LlmToolCall.parseOllama(nativeToolCalls);
            for (LlmToolCall tc : nativeTools) {
                String dir = tc.toDirective();
                if (dir != null && seenDirs.add(dir)) {
                    directives.add(LlmFetchDirective.of(dir));
                    Log.info(LogSubsystem.MSG, "native tool-call parsed: " + tc.name + " -> " + dir);
                }
            }
        }

        return directives;
    }
}