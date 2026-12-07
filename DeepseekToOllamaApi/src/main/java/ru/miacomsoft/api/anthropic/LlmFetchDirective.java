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
 *         [FETCH] python:               ← многострочный Python (код ниже)
 *         import math
 *         print(math.pi)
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
     * Многострочные директивы:
     *   - write:, remember:    — ВСЕГДА захватывают все последующие строки
     *                            до следующего `[FETCH]` или до конца текста
     *                            (контент неотделим от директивы по смыслу).
     *   - python:, python+:    — только если строка после `[FETCH]` — это
     *                            ровно `python:` / `python+:` без хвоста.
     *                            Тогда код идёт со следующей строки.
     *                            Если же в строке уже есть код
     *                            (`python:print(1)`) или управляющая команда
     *                            (`python:stop`, `python:reset`), директива
     *                            считается однострочной — это защищает
     *                            от «проглатывания» случайного текста ниже.
     *
     * Однострочные директивы (read:, sql:, show:, curl:, recall:, delete:,
     * exec:, grep:, js: и т.д.) — берут только свою строку.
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

            // python:/python+: — multiline только при пустом хвосте после
            // двоеточия. Это позволяет LLM надёжно писать:
            //     [FETCH] python:
            //     x = 1
            //     print(x)
            // и при этом сохранить однострочность `python:stop`,
            // `python:print(1)`, `python:status` — они не будут захватывать
            // следующий абзац текста.
            boolean pythonEmptyRest =
                    lower.equals("python:") || lower.equals("python+:");

            boolean multiline =
                    lower.startsWith("write:")
                            || lower.startsWith("remember:")
                            || pythonEmptyRest;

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