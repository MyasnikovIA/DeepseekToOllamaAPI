package ru.miacomsoft.api.hermes;

import ru.miacomsoft.api.db.DbConnectionInfo;
import ru.miacomsoft.api.db.DbRegistry;
import ru.miacomsoft.api.memory.MemoryService;
import ru.miacomsoft.api.utils.AppConfig;

import java.util.List;

/**
 * Hermes-промпт: [SYSTEM INSTRUCTION: TOOL MODE] — инструкция использовать
 * нативные JSON tool-calls вместо текстовых [FETCH]-директив.
 *
 * Используется, когда клиент передал tools[] (isToolMode=true). В этом режиме
 * Ollama получает tools[] в запросе и модель может эмитить tool_calls напрямую;
 * дополнительно мы напоминаем ей:
 *   - не «думать вслух» про существование пути;
 *   - не делать cd, передавать абсолютный путь сразу;
 *   - эмитить tool-call в НАЧАЛЕ ответа;
 *   - использовать команды текущей ОС.
 *
 * Динамические блоки (включаются только если в системе есть что показать):
 *   - DATABASES      (allow_llm_db=true, DbRegistry не пуст) — tool "query_database"
 *   - LONG-TERM MEMORY (allow_llm_memory=true, MemoryService активен) — tools
 *                     "recall_memory" и (опционально) "remember_memory"
 */
public final class HermesPrompt {

    public static final String TOOL_MODE_MARKER = "[SYSTEM INSTRUCTION: TOOL MODE]";

    private HermesPrompt() {}

    /**
     * Возвращает блок TOOL MODE с подстановкой текущей ОС и примерами
     * под Windows / Unix, а также (если включены) блоками DATABASES и
     * LONG-TERM MEMORY.
     */
    public static String toolModeHint() {
        String os = System.getProperty("os.name", "").toLowerCase();
        boolean isWin = os.contains("win");
        String osName = System.getProperty("os.name", "?");

        String ex1 = isWin
                ? "{\"tool\": \"execute_command\", \"args\": [\"dir\", \"C:\\\\!del\"]}"
                : "{\"tool\": \"execute_command\", \"args\": [\"ls\", \"-la\", \"/tmp\"]}";
        String ex2 = isWin
                ? "{\"tool\": \"list_directory\", \"args\": {\"path\": \"C:\\\\!del\"}}"
                : "{\"tool\": \"list_directory\", \"args\": {\"path\": \"/tmp\"}}";

        StringBuilder sb = new StringBuilder();
        sb.append(String.join("\n",
                "",
                TOOL_MODE_MARKER,
                "You have native access to tools (JSON tool calls).",
                "1. STOP OVERTHINKING. Do NOT write long paragraphs debating if a path exists or how to change directories.",
                "2. You DO NOT need to 'cd' or 'enter' a directory. Pass the absolute path directly to the tool.",
                "3. DO NOT reject paths with unusual characters (like '!', '-', or spaces).",
                "4. If the user asks to use a specific shell command (like `dir`, `ls`, `cat`), use the `execute_command` tool.",
                "5. ALWAYS emit the tool call at the VERY BEGINNING of your response, not at the end of your thinking process.",
                "",
                "OPERATING SYSTEM: " + osName,
                isWin ? "You are on WINDOWS. Use Windows commands: dir, type, cd, where."
                        : "You are on UNIX. Use Unix commands: ls, cat, cd, which.",
                "Example for listing files:",
                ex1,
                "or",
                ex2));

        String db = dbBlock();
        if (!db.isEmpty()) sb.append("\n").append(db);

        String mem = memoryBlock();
        if (!mem.isEmpty()) sb.append("\n").append(mem);

        return sb.toString();
    }

    /** true, если system-промпт уже содержит [SYSTEM INSTRUCTION: TOOL MODE]. */
    public static boolean alreadyInjected(String systemText) {
        return systemText != null && systemText.contains(TOOL_MODE_MARKER);
    }

    /**
     * Возвращает original + блок TOOL MODE. Если original уже содержит маркер —
     * возвращает original без изменений.
     */
    public static String withToolMode(String original) {
        String base = original == null ? "" : original.trim();
        if (alreadyInjected(base)) return original;
        return base.isEmpty()
                ? toolModeHint().trim()
                : base + "\n\n" + toolModeHint();
    }

    /**
     * Блок DATABASES для tool-mode: инструмент "query_database" должен быть
     * объявлен в tools[] (OpenAIChatHandler / AnthropicMessagesHandler добавляют
     * его автоматически при allow_llm_db=true).
     */
    private static String dbBlock() {
        AppConfig cfg = AppConfig.current();
        if (!cfg.allowLlmDb) return "";

        List<DbConnectionInfo> connections = DbRegistry.list();
        if (connections.isEmpty()) return "";

        StringBuilder sb = new StringBuilder();
        sb.append("DATABASES (via `query_database` tool):\n");
        sb.append("You can run SQL against named database connections. ");
        sb.append("Call the `query_database` tool with arguments:\n");
        sb.append("  { \"connection\": \"<name>\", \"sql\": \"<SQL query>\" }\n");
        sb.append("Example: { \"connection\": \"prod\", \"sql\": \"SELECT id, name FROM users WHERE id = 42\" }\n");
        sb.append("Available connections:\n");
        for (DbConnectionInfo c : connections) {
            sb.append("  - ").append(c.name)
                    .append(" (").append(c.effectiveType()).append(")\n");
        }
        if (!cfg.allowLlmDbWrite) {
            sb.append("You are RESTRICTED to read-only SELECT/SHOW/DESCRIBE-style queries. ")
                    .append("INSERT/UPDATE/DELETE/DDL will be rejected.\n");
        } else {
            sb.append("Write queries (INSERT/UPDATE/DELETE/DDL) are ALLOWED — use with caution.\n");
        }
        sb.append("The result is returned to you as an `=== SQL START/END ===` block.")
                .append(" Prefer emitting the tool call at the VERY BEGINNING of your response.");
        return sb.toString();
    }

    /**
     * Блок LONG-TERM MEMORY для tool-mode:
     *   - "recall_memory" — читает записи по key или через semantic search;
     *   - "remember_memory" — пишет новую пару key→value (только если allow_llm_memory_write=true).
     *
     * Соответствующие инструменты объявляются в tools[] автоматически
     * (см. OpenAIChatHandler.maybeInjectMemoryTools / AnthropicMessagesHandler.maybeInjectMemoryTools).
     */
    private static String memoryBlock() {
        AppConfig cfg = AppConfig.current();
        if (!cfg.allowLlmMemory) return "";
        if (!MemoryService.enabled()) return "";

        StringBuilder sb = new StringBuilder();
        sb.append("LONG-TERM MEMORY (key→value + semantic search):\n");
        sb.append("You have a `recall_memory` tool. Use it when the user's question may be answered ");
        sb.append("from stored knowledge (notes, connection parameters, configuration snippets, command templates).\n");
        sb.append("Arguments for `recall_memory`:\n");
        sb.append("  { \"mode\": \"key\",    \"query\": \"<key-name>\" }  — exact key lookup\n");
        sb.append("  { \"mode\": \"search\", \"query\": \"<free text>\" } — semantic top-K search\n");
        sb.append("Examples:\n");
        sb.append("  { \"mode\": \"key\",    \"query\": \"prod-db\" }\n");
        sb.append("  { \"mode\": \"search\", \"query\": \"connection parameters for staging\" }\n");
        if (cfg.allowLlmMemoryWrite) {
            sb.append("You also have a `remember_memory` tool:\n");
            sb.append("  { \"key\": \"<name>\", \"value\": \"<text>\", \"category\": \"<optional>\" }\n");
            sb.append("Use it to persist durable facts the user asked you to remember. ");
            sb.append("For connection parameters prefer category=\"db_connection\", for reusable commands category=\"command\".\n");
        } else {
            sb.append("Write to memory is DISABLED for you (`allow_llm_memory_write=false`). ")
                    .append("Only the user can add entries via `memory: remember ...`.\n");
        }
        sb.append("Tool result is returned as an `=== MEMORY START/END ===` block with source, timestamps and entries.");
        return sb.toString();
    }
}