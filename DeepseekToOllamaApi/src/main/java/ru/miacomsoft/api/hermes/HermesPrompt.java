package ru.miacomsoft.api.hermes;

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
 * Весь текст этого блока живёт в hermes-пакете — Anthropic-протокол его
 * не использует.
 */
public final class HermesPrompt {

    public static final String TOOL_MODE_MARKER = "[SYSTEM INSTRUCTION: TOOL MODE]";

    private HermesPrompt() {}

    /**
     * Возвращает блок TOOL MODE с подстановкой текущей ОС и примерами
     * под Windows / Unix.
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

        return String.join("\n",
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
                ex2);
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
}