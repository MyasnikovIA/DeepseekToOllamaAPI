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
 *
 * Поддерживает ТРИ источника, все с общей дедупликацией по строке директивы:
 *
 *   1) нативные tool_calls (Ollama JSON)                    → LlmToolCall.parseOllama → toDirective()
 *   2) текстовые JSON tool-calls (Hermes/DeepSeek style)    → LlmToolCall.parseText    → toDirective()
 *   3) текстовые [FETCH]-директивы (Anthropic-совместимые)  → LlmFetchDirective.parse
 *
 * Пункт (3) включается для OpenAI-клиентов, которые НЕ передают tools[]
 * (isToolMode=false). В этом режиме OpenAIChatHandler вставляет в system-промпт
 * AnthropicPrompt.fetchProtocol(...) — то есть просит модель эмитить
 * [FETCH] read:/readdir:/curl:/exec:/show:/grep:/sql:/recall:/remember:.
 * Без этого парсера такие директивы просто игнорировались бы.
 *
 * Дедупликация единая по всем источникам: одна и та же строка "sql:prod ..."
 * из текста и из native tool-call'а выполнится один раз.
 */
public class HermesDirectiveExtractor implements LlmDirectiveExtractor {

    @Override
    public List<LlmFetchDirective> extract(StringBuilder answerBuilder, String thinking,
                                           JSONArray nativeToolCalls, SseWriter sse) {
        String answer = answerBuilder.toString();
        String combinedForParse = answer + "\n" + thinking;

        // 1. Текстовые JSON tool-call'ы (Hermes JSON-формат)
        List<LlmToolCall> textTools = LlmToolCall.parseText(combinedForParse);

        // 2. Текстовые [FETCH]-директивы (Anthropic-формат; используется, когда
        //    клиент не прислал tools[] и работает через fetch-протокол)
        List<LlmFetchDirective> fetchDirs = LlmFetchDirective.parse(combinedForParse);

        // 3. Fallback от EMPTY_RESPONSE:
        //    если контента нет, thinking не пуст и в ответе/мыслях НЕТ ни одного
        //    вызова (ни tool-call, ни [FETCH]) — выводим мысли как обычный ответ.
        //    Раньше условие проверяло только thinkTools; теперь учитываем и
        //    [FETCH]-директивы, иначе модель, которая «в мыслях» решила
        //    [FETCH] read:..., показала бы рассуждения пользователю, а потом
        //    ещё и выполнила fetch.
        boolean hasAnyCall = !textTools.isEmpty()
                || !fetchDirs.isEmpty()
                || (nativeToolCalls != null && !nativeToolCalls.isEmpty());
        if (answer.trim().isEmpty() && !thinking.trim().isEmpty() && !hasAnyCall) {
            String fallbackText = "\n\n*(Model generated only thinking process, here it is:)*\n\n"
                    + thinking;
            if (sse != null) sse.textDelta(fallbackText);
            answerBuilder.append(thinking);
        }

        List<LlmFetchDirective> directives = new ArrayList<>();
        Set<String> seenDirs = new HashSet<>();

        // (A) Текстовые JSON tool-call'ы → директивы
        for (LlmToolCall tc : textTools) {
            String dir = tc.toDirective();
            if (dir != null && seenDirs.add(dir)) {
                directives.add(LlmFetchDirective.of(dir));
                Log.info(LogSubsystem.MSG, "text tool-call parsed: " + tc.name + " -> " + dir);
            }
        }

        // (B) [FETCH]-директивы из текста/мыслей
        for (LlmFetchDirective d : fetchDirs) {
            if (seenDirs.add(d.directive())) {
                directives.add(d);
                Log.info(LogSubsystem.MSG, "[FETCH] directive parsed: " + d.directive());
            }
        }

        // (C) Нативные tool-call'ы из Ollama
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