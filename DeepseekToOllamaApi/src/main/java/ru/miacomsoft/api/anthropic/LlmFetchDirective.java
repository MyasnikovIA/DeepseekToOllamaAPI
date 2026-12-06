package ru.miacomsoft.api.anthropic;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Одна fetch-директива, извлечённая из ответа LLM.
 *
 * Формат (на отдельной строке):
 *
 *   [FETCH] read:../config/settings.xml
 *   [FETCH] readdir:./subdir
 *   [FETCH] curl: -H "Accept: application/json" https://api.example.com/items
 *
 * Пробел после "[FETCH]" не обязателен.
 */
public final class LlmFetchDirective {

    /** Строка, начинающаяся с "[FETCH]" (с необязательными пробелами перед/после). */
    private static final Pattern DIRECTIVE_LINE =
            Pattern.compile("(?m)^[ \\t]*\\[FETCH\\][ \\t]*(.+?)[ \\t]*$");

    private final String rawLine;    // полная исходная строка
    private final String directive;  // "read:...", "readdir:...", "curl:..."

    private LlmFetchDirective(String rawLine, String directive) {
        this.rawLine = rawLine;
        this.directive = directive;
    }

    /** Публичная фабрика для создания директивы из кода (например, из tool-call). */
    public static LlmFetchDirective of(String directive) {
        if (directive == null || directive.isBlank()) {
            throw new IllegalArgumentException("empty directive");
        }
        return new LlmFetchDirective("[FETCH] " + directive.trim(), directive.trim());
    }

    public String rawLine()   { return rawLine; }
    public String directive() { return directive; }

    public boolean isRead()    { return directive.toLowerCase().startsWith("read:"); }
    public boolean isReadDir() { return directive.toLowerCase().startsWith("readdir:"); }
    public boolean isCurl()    { return directive.toLowerCase().startsWith("curl:"); }

    /**
     * Извлекает все fetch-директивы из текста в порядке появления.
     * Пустые директивы ("[FETCH]" без аргументов) игнорируются.
     */
    public static List<LlmFetchDirective> parse(String text) {
        if (text == null || text.isEmpty()) return Collections.emptyList();
        List<LlmFetchDirective> out = new ArrayList<>();
        Matcher m = DIRECTIVE_LINE.matcher(text);
        while (m.find()) {
            String dir = m.group(1).trim();
            if (dir.isEmpty()) continue;
            out.add(new LlmFetchDirective(m.group(), dir));
        }
        return out;
    }

    /**
     * Возвращает текст без [FETCH]-строк.
     * Используется, если нужно показать «чистый» ответ LLM без служебных директив.
     */
    public static String stripDirectives(String text) {
        if (text == null) return "";
        return DIRECTIVE_LINE.matcher(text).replaceAll("");
    }
}