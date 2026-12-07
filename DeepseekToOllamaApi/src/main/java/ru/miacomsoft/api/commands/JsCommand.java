package ru.miacomsoft.api.commands;

import ru.miacomsoft.api.core.RuntimeState;
import ru.miacomsoft.api.memory.MemoryEntry;
import ru.miacomsoft.api.memory.MemoryService;
import ru.miacomsoft.api.utils.AppConfig;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;

import java.io.IOException;
import java.util.List;
import java.util.Locale;

/**
 * Экспандер "js:" — выполнение JavaScript в браузере пользователя.
 *
 * Формы:
 *   js:alert("Hello")              — выполнить код
 *   js:my_script_name              — выполнить скрипт из памяти (если он там есть)
 *   js+:<code>                     — выполнить и передать результат в историю LLM
 *
 * Управление скриптами (доступно и пользователю, и LLM):
 *   js:save <name> <description> \n <code>  — сохранить скрипт
 *   js:list                        — список сохранённых скриптов
 *   js:delete <name>               — удалить скрипт
 */
public class JsCommand implements ContextExpander {

    @Override
    public boolean matches(String input) {
        String lower = input.toLowerCase(Locale.ROOT).trim();
        return lower.equals("js")
                || lower.equals("js:")
                || lower.startsWith("js:")
                || lower.startsWith("js+:");
    }

    @Override
    public boolean allowedForLlm() {
        return true; // LLM всегда может запросить выполнение JS
    }

    @Override
    public boolean visibleToUser() {
        return true;
    }

    @Override
    public boolean isTerminal(String input) {
        // js+ передаёт управление дальше (результат уходит в LLM), js: завершает
        return !input.toLowerCase(Locale.ROOT).startsWith("js+:");
    }

    @Override
    public String expand(String input) throws IOException {
        if (input == null) throw new IOException("empty input");

        boolean returnToLlm = input.toLowerCase(Locale.ROOT).startsWith("js+:");
        String raw = input.substring(returnToLlm ? 4 : 3).trim();

        if (raw.isEmpty()) {
            throw new IOException("usage: `js:<code>` or `js:<script_name>`");
        }

        // --- Управление скриптами в памяти ---
        String lower = raw.toLowerCase(Locale.ROOT);
        if (lower.equals("list")) {
            return listScripts();
        }
        if (lower.startsWith("delete ")) {
            return deleteScript(raw.substring(7).trim());
        }
        if (lower.startsWith("save ")) {
            return saveScript(raw.substring(5).trim());
        }

        // --- Выполнение ---
        String code = resolveCode(raw);

        Log.info(LogSubsystem.CMD, "JS execute: " + code.substring(0, Math.min(50, code.length())) + "...");

        StringBuilder sb = new StringBuilder();
        sb.append("=== JS EXECUTION ===\n");
        sb.append("```js-exec\n");
        sb.append(code).append("\n");
        sb.append("```\n");
        sb.append("=== JS END ===\n");

        if (returnToLlm) {
            sb.append("\n*[Note: The browser executed the script above. Check the console or UI for results.]*");
        }

        return sb.toString();
    }

    /**
     * Если raw совпадает с именем скрипта в памяти (category="js_script"),
     * возвращает его код. Иначе считает raw самим кодом.
     */
    private String resolveCode(String raw) {
        if (MemoryService.enabled() && raw.matches("^[a-zA-Z0-9_\\-]+$")) {
            MemoryEntry entry = MemoryService.recallByKey(raw);
            if (entry != null && "js_script".equalsIgnoreCase(entry.category)) {
                Log.info(LogSubsystem.CMD, "JS resolved from memory: " + raw);
                return entry.value;
            }
        }
        return raw;
    }

    private String listScripts() {
        if (!MemoryService.enabled()) {
            return "*(memory disabled — cannot list scripts)*";
        }
        List<MemoryEntry> entries = MemoryService.listByCategory("js_script");
        if (entries.isEmpty()) {
            return "*(no saved JS scripts)*";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("=== SAVED JS SCRIPTS ===\n");
        for (MemoryEntry e : entries) {
            sb.append("- **").append(e.key).append("**");
            if (e.metadata != null && !e.metadata.isBlank()) {
                sb.append(" — ").append(e.metadata);
            }
            sb.append("\n");
        }
        sb.append("=======================\n");
        return sb.toString();
    }

    private String saveScript(String args) throws IOException {
        if (!MemoryService.enabled()) throw new IOException("memory disabled");

        // Формат: name description \n code
        int nl = args.indexOf('\n');
        if (nl < 0) throw new IOException("usage: `js:save <name> [description] \\n <code>`");

        String header = args.substring(0, nl).trim();
        String code = args.substring(nl + 1);

        String[] parts = header.split("\\s+", 2);
        String name = parts[0];
        String description = parts.length > 1 ? parts[1].trim() : "";

        MemoryService.Result res = MemoryService.remember(name, code, "js_script", description);
        if (!res.ok) throw new IOException("save failed: " + res.message);

        return "✅ Script **" + name + "** saved to long-term memory.\n";
    }

    private String deleteScript(String name) {
        if (!MemoryService.enabled()) return "*(memory disabled)*";
        boolean ok = MemoryService.forget(name);
        return ok ? "✅ Script **" + name + "** deleted.\n" : "❌ Script **" + name + "** not found.\n";
    }

    @Override
    public String getName() {
        return "js:<code> | js:<script_name> | js:save <name> \\n <code> | js:list | js:delete <name>";
    }

    @Override
    public String getDescription() {
        return "Execute JavaScript in the user's browser. Can run raw code or scripts saved in long-term memory (category `js_script`). "
                + "`js+:` also sends the execution result to the LLM.";
    }
}