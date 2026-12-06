package ru.miacomsoft.api.anthropic;

import org.json.JSONArray;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;
import ru.miacomsoft.api.utils.SseWriter;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Извлекает директивы (команды) из ответа LLM в Anthropic-режиме.
 *
 * Два источника:
 *   1) Текстовые [FETCH]-директивы — инструкция [FETCH-PROTOCOL] их описывает.
 *   2) Native tool-calls — используются, если клиент передал tools[] (например,
 *      инструмент "query_database" для доступа к БД). В остальном это та же
 *      директива "sql:<connection> <query>", что и через [FETCH] sql:...
 *
 * Дедупликация — по строке директивы (Set<String>).
 */
public class AnthropicDirectiveExtractor implements LlmDirectiveExtractor {

    @Override
    public List<LlmFetchDirective> extract(StringBuilder answerBuilder, String thinking,
                                           JSONArray nativeToolCalls, SseWriter sse) {
        // 1. Текстовые [FETCH]-директивы: в ответе и в блоке reasoning.
        String combined = answerBuilder.toString() + "\n" + thinking;
        List<LlmFetchDirective> directives = new ArrayList<>(LlmFetchDirective.parse(combined));

        Set<String> seen = new HashSet<>();
        for (LlmFetchDirective d : directives) seen.add(d.directive());

        // 2. Native tool-calls (например, query_database от Ollama).
        if (nativeToolCalls != null && !nativeToolCalls.isEmpty()) {
            for (LlmToolCall tc : LlmToolCall.parseOllama(nativeToolCalls)) {
                String dir = tc.toDirective();
                if (dir != null && seen.add(dir)) {
                    directives.add(LlmFetchDirective.of(dir));
                    Log.info(LogSubsystem.MSG, "native tool-call parsed: " + tc.name + " -> " + dir);
                }
            }
        }

        return directives;
    }
}