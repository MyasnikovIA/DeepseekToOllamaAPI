package ru.miacomsoft.api.commands;

import ru.miacomsoft.api.core.FileRegistry;
import ru.miacomsoft.api.memory.MemoryEntry;
import ru.miacomsoft.api.memory.MemoryService;
import ru.miacomsoft.api.utils.AppConfig;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

/**
 * Экспандер "recall:…" — извлечение из долговременной памяти.
 *
 * Режимы:
 *   recall:key:<name>              — точное извлечение по ключу.
 *   recall:search:<query>          — embedding-поиск (top-K из config.json).
 *   recall:<query>                 — синоним search (для удобства LLM).
 *
 *   recall:file:key:<name>         — то же, но результат кладётся в FileRegistry
 *                                    (с пометкой source=long-term-memory) — в контекст
 *                                    попадает короткая ссылка на file_id.
 *   recall:file:search:<query>     — аналогично.
 *
 * Поведение по умолчанию (invisibleToUser=false, как read:/readdir:) — контент
 * уходит в контекст LLM, пользователь видит только строку прогресса.
 *
 * Доступность для LLM:
 *   - allowedForLlm() возвращает AppConfig.allowLlmMemory.
 *   - В fetch-протоколе (Anthropic) LLM вызывает через `[FETCH] recall:…`.
 *   - В tool-режиме (Hermes) LLM вызывает через native tool `recall_memory`
 *     (см. OpenAIChatHandler.maybeInjectMemoryTools).
 */
public class RecallCommand implements ContextExpander {

    @Override
    public boolean matches(String input) {
        String lower = input.toLowerCase(Locale.ROOT);
        return lower.equals("recall")
                || lower.equals("recall:")
                || lower.startsWith("recall:");
    }

    @Override
    public boolean allowedForLlm() {
        return AppConfig.current().allowLlmMemory;
    }

    @Override
    public String expand(String input) throws IOException {
        if (!MemoryService.enabled()) {
            throw new IOException("long-term memory disabled: " + MemoryService.initError());
        }
        if (input == null) throw new IOException("empty input");

        // Отрезаем "recall:"
        String raw = input.substring(input.indexOf(':') + 1).trim();
        if (raw.isEmpty()) {
            throw new IOException("usage: `recall:key:<name>` / `recall:search:<query>` / "
                    + "`recall:file:key:<name>` / `recall:file:search:<query>`");
        }

        // Режим file: (выгрузка в FileRegistry)
        boolean toFile = false;
        if (raw.toLowerCase(Locale.ROOT).startsWith("file:")) {
            toFile = true;
            raw = raw.substring(5).trim();
        }

        // Режим key: / search: / fallback → search
        String mode;
        String arg;
        int colon = raw.indexOf(':');
        if (colon < 0) {
            mode = "search";
            arg = raw;
        } else {
            String prefix = raw.substring(0, colon).toLowerCase(Locale.ROOT);
            arg = raw.substring(colon + 1).trim();
            if (prefix.equals("key") || prefix.equals("search")) {
                mode = prefix;
            } else {
                // Неизвестный префикс — считаем весь raw запросом поиска
                mode = "search";
                arg = raw;
            }
        }
        if (arg.isEmpty()) {
            throw new IOException("empty " + mode + " argument for recall:");
        }

        Log.info(LogSubsystem.RUNTIME, "recall: mode=" + mode + ", toFile=" + toFile + ", arg=" + arg);

        // Извлечение
        if (mode.equals("key")) {
            MemoryEntry e = MemoryService.recallByKey(arg);
            if (e == null) {
                throw new IOException("memory has no entry with key `" + arg + "`");
            }
            List<MemoryEntry> single = List.of(e);
            return toFile
                    ? dumpToFile(single, "key:" + arg)
                    : MemoryService.buildMemoryBlock(single, "key:" + arg);
        } else {
            List<MemoryEntry> hits = MemoryService.search(arg);
            if (hits.isEmpty()) {
                String empty = MemoryService.buildMemoryBlock(
                        List.of(), "search:" + arg);
                return toFile
                        ? dumpToFile(List.of(), "search:" + arg)
                        : empty;
            }
            return toFile
                    ? dumpToFile(hits, "search:" + arg)
                    : MemoryService.buildMemoryBlock(hits, "search:" + arg);
        }
    }

    @Override
    public String getName() {
        return "recall:key:<name> | recall:search:<query>";
    }

    @Override
    public String getDescription() {
        return "Retrieve entries from long-term memory (SQLite + embeddings). "
                + "`recall:key:<name>` — exact key lookup; "
                + "`recall:search:<query>` — semantic search (top-K by config); "
                + "`recall:<query>` — same as search. "
                + "Prefix with `file:` to dump the result into FileRegistry "
                + "(marked with source=long-term-memory) instead of context: "
                + "`recall:file:key:<name>`, `recall:file:search:<query>`.";
    }

    // ============================================================
    //  Выгрузка в FileRegistry с пометкой источника
    // ============================================================

    private String dumpToFile(List<MemoryEntry> entries, String queryDescription) throws IOException {
        String block = MemoryService.buildMemoryBlock(entries, queryDescription);

        String fileName = "memory-recall-" + System.currentTimeMillis() + ".txt";
        byte[] bytes = block.getBytes(StandardCharsets.UTF_8);
        String base64 = Base64.getEncoder().encodeToString(bytes);
        long memSize = bytes.length + (long) base64.length() * 2;

        FileRegistry.FileData data = new FileRegistry.FileData(
                fileName, "text/plain", base64, memSize);
        String fileId = FileRegistry.generateId();
        if (!FileRegistry.put(fileId, data)) {
            throw new IOException("file storage limit exceeded for memory-recall dump "
                    + "(see file: stats)");
        }

        // Что возвращается в контекст LLM: короткая справка + краткое содержание,
        // чтобы LLM знала, что файл создан и о чём он.
        StringBuilder sb = new StringBuilder();
        sb.append("=== MEMORY-FILE START ===\n");
        sb.append("source: long-term-memory\n");
        sb.append("fetched_at: ").append(java.time.Instant.now()).append("\n");
        sb.append("query: ").append(queryDescription).append("\n");
        sb.append("file_id: ").append(fileId).append("\n");
        sb.append("file_name: ").append(fileName).append("\n");
        sb.append("size_bytes: ").append(bytes.length).append("\n");
        sb.append("entries: ").append(entries.size()).append("\n");
        sb.append("--- keys ---\n");
        for (MemoryEntry e : entries) {
            sb.append("- ").append(e.key)
                    .append(" (").append(e.category)
                    .append(", updated=").append(java.time.Instant.ofEpochMilli(e.updatedAt))
                    .append(")\n");
        }
        sb.append("note: full content is stored in FileRegistry as `").append(fileName)
                .append("` (id=").append(fileId).append("). ")
                .append("You can read it with `show:` if your client exposes file_id, ")
                .append("or ask the user to open it.\n");
        sb.append("=== MEMORY-FILE END ===\n");
        return sb.toString();
    }
}