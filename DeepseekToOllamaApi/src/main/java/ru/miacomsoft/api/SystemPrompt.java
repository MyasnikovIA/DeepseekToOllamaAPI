package ru.miacomsoft.api;

/**
 * Статические фрагменты, добавляемые в системный промпт LLM.
 *
 * Главное — блок [FETCH-PROTOCOL]: правила, по которым LLM понимает,
 * что может запросить дозагрузку контекста, и в каком формате это делать.
 * Парсинг выполняет {@link LlmFetchDirective}, исполнение —
 * {@link FetchOrchestrator}.
 */
public final class SystemPrompt {

    /**
     * Маркер, по которому мы определяем, что протокол уже добавлен
     * в системный промпт. Нужен, чтобы не дублировать блок при повторной
     * сборке истории (уточнения, повторные итерации).
     */
    public static final String FETCH_PROTOCOL_MARKER = "[FETCH-PROTOCOL]";

    private static final String FETCH_PROTOCOL = String.join("\n",
            "[FETCH-PROTOCOL]",
            "",
            "You can request additional context before answering. Use this when the",
            "user's question depends on content you do not currently have: a relative",
            "reference found inside an already loaded file, a URL, a directory listing,",
            "or any other externally reachable resource.",
            "",
            "To request content, emit one or more directives on their own lines, each",
            "starting with the tag [FETCH] followed immediately by the fetch command.",
            "Supported commands are the same ones the human user can type:",
            "",
            "  [FETCH] read:<path>            — load a single text file",
            "  [FETCH] readdir:<path>         — load all text files in a directory",
            "  [FETCH] curl:<curl-args>       — fetch via system curl (GET/POST/headers/etc.)",
            "",
            "Path rules for read:/readdir:",
            "  • `path` or `./path` is resolved against the working directory.",
            "  • `~/path` resolves against the user home.",
            "  • `/abs/path` and `C:\\\\abs\\\\path` are absolute.",
            "  • `@path` (leading @) resolves against the directory of the LAST read file.",
            "    Prefer `@…` when the reference comes from inside another loaded file,",
            "    because that file's block includes a `dir:` line telling you its base.",
            "",
            "Example — a loaded file at /proj/src/Main.java contains",
            "`// see ../config/settings.xml`. To load it, emit on a separate line:",
            "",
            "  [FETCH] read:@../config/settings.xml",
            "",
            "Then continue your answer after that line. The system will:",
            "  1. pause your current answer,",
            "  2. run the directive(s),",
            "  3. append the results to the conversation as a user message tagged",
            "     `[system: automatic refinement, iteration N]`,",
            "  4. call you again to continue.",
            "",
            "You may issue several [FETCH] lines in one answer; they execute in order.",
            "Do not invent file contents — if a fetch fails, say so and continue with",
            "the information you do have. Do not issue [FETCH] for paths that are",
            "already in the conversation (they are already visible to you).",
            "",
            "If you do not need additional context, answer normally and do NOT emit any",
            "[FETCH] directives.",
            "[/FETCH-PROTOCOL]");

    private SystemPrompt() {}

    /**
     * true, если системный промпт уже содержит блок [FETCH-PROTOCOL].
     */
    public static boolean alreadyInjected(String systemText) {
        return systemText != null && systemText.contains(FETCH_PROTOCOL_MARKER);
    }

    /**
     * Возвращает системный промпт с инъектированным блоком [FETCH-PROTOCOL].
     *
     *   - allowFetch=false → возвращает original как есть (без блока);
     *   - original уже содержит маркер → возвращает original как есть;
     *   - original пуст → возвращает один блок протокола;
     *   - иначе → original + "\n\n" + блок протокола.
     */
    public static String withFetchProtocol(String original) {
        if (!AppConfig.current().allowLlmFetch) return original == null ? "" : original;
        if (alreadyInjected(original)) return original;
        String base = original == null ? "" : original.trim();
        if (base.isEmpty()) return FETCH_PROTOCOL;
        return base + "\n\n" + FETCH_PROTOCOL;
    }
}