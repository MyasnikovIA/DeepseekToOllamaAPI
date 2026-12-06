package ru.miacomsoft.api.anthropic;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Одна fetch-директива, извлечённая из ответа LLM.
 * Формат: [FETCH] read:../config/settings.xml
 *         [FETCH] write:src/Main.java
 *         public class Main { ... }   ← многострочный контент
 */
public final class LlmFetchDirective {

    private final String directive;

    private LlmFetchDirective(String directive) {
        this.directive = directive;
    }

    /** Публичная фабрика для создания директивы из кода (например, из tool-call). */
    public static LlmFetchDirective of(String directive) {
        if (directive == null || directive.isBlank()) {
            throw new IllegalArgumentException("empty directive");
        }
        return new LlmFetchDirective(directive.trim());
    }

    public String directive() { return directive; }

    public boolean isRead()    { return directive.toLowerCase(Locale.ROOT).startsWith("read:"); }
    public boolean isCurl()    { return directive.toLowerCase(Locale.ROOT).startsWith("curl:"); }
    public boolean isWrite()   { return directive.toLowerCase(Locale.ROOT).startsWith("write:"); }
    public boolean isDelete()  { return directive.toLowerCase(Locale.ROOT).startsWith("delete:"); }

    /**
     * Извлекает fetch-директивы из текста в порядке появления.
     *
     * Многострочные директивы (write:, remember:):
     *   - захватывают все последующие строки до следующего `[FETCH]` или до конца текста;
     *   - эти строки становятся частью директивы (отделены \n).
     *
     * Однострочные директивы (read:, sql:, show:, curl:, recall:, delete: и т.д.):
     *   - берут только свою строку (как раньше).
     */
    public static List<LlmFetchDirective> parse(String text) {
        if (text == null || text.isEmpty()) return Collections.emptyList();

        List<LlmFetchDirective> out = new ArrayList<>();
        String[] lines = text.split("\\r?\\n", -1);
        int i = 0;

        while (i < lines.length) {
            String line = lines[i];
            String trimmed = line.trim();

            if (!trimmed.startsWith("[FETCH]")) {
                i++;
                continue;
            }

            String directive = trimmed.substring("[FETCH]".length()).trim();
            if (directive.isEmpty()) {
                i++;
                continue;
            }

            String lower = directive.toLowerCase(Locale.ROOT);
            boolean multiline = lower.startsWith("write:") || lower.startsWith("remember:");

            if (multiline) {
                StringBuilder content = new StringBuilder();
                i++;
                while (i < lines.length && !lines[i].trim().startsWith("[FETCH]")) {
                    if (content.length() > 0) content.append('\n');
                    content.append(lines[i]);
                    i++;
                }
                if (content.length() > 0) {
                    directive = directive + "\n" + content;
                }
            } else {
                i++;
            }

            out.add(new LlmFetchDirective(directive));
        }

        return out;
    }
}