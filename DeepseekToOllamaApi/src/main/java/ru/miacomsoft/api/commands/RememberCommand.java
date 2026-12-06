package ru.miacomsoft.api.commands;

import ru.miacomsoft.api.db.DbConnectionInfo;
import ru.miacomsoft.api.db.DbRegistry;
import ru.miacomsoft.api.memory.MemoryService;
import ru.miacomsoft.api.utils.AppConfig;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;

import java.io.IOException;
import java.util.Locale;

/**
 * Экспандер "remember:<key> [<category>] = <value>" — запись в долговременную память.
 *
 * Используется LLM в двух режимах:
 *   - Anthropic (fetch-протокол): [FETCH] remember:prod-db db_connection = jdbc:...
 *   - Hermes / OpenAI (native tool-call): инструмент remember_memory,
 *     который в LlmToolCall.toDirective() превращается в ту же строку.
 *
 * Особый случай: category="db_connection" → подключение автоматически
 * регистрируется в DbRegistry под именем key (см. MemoryService.remember).
 * Формат value: jdbc:<url> [user=...] [password=...] [type=...] [driver=...].
 *
 * Права:
 *   allowedForLlm() == AppConfig.allowLlmMemoryWrite
 *   (не путать с allowLlmMemory — это разрешение на ЧТЕНИЕ, его реализует RecallCommand).
 */
public class RememberCommand implements ContextExpander {

    @Override
    public boolean matches(String input) {
        String lower = input.toLowerCase(Locale.ROOT);
        return lower.equals("remember")
                || lower.equals("remember:")
                || lower.startsWith("remember:");
    }

    @Override
    public boolean allowedForLlm() {
        return AppConfig.current().allowLlmMemoryWrite;
    }

    @Override
    public String expand(String input) throws IOException {
        if (!MemoryService.enabled()) {
            throw new IOException("long-term memory disabled: " + MemoryService.initError());
        }
        if (input == null) throw new IOException("empty input");

        String raw = input.substring(input.indexOf(':') + 1).trim();
        if (raw.isEmpty()) {
            throw new IOException("usage: `remember:<key> [<category>] = <value>`");
        }

        int eq = raw.indexOf('=');
        if (eq < 0) {
            throw new IOException("missing '=' — expected `remember:<key> [<category>] = <value>`");
        }

        String lhs = raw.substring(0, eq).trim();
        String value = raw.substring(eq + 1).trim();
        if (lhs.isEmpty() || value.isEmpty()) {
            throw new IOException("both key and value are required");
        }

        String key;
        String category;
        int sp = lhs.indexOf(' ');
        if (sp < 0) {
            key = lhs;
            category = "text";
        } else {
            key = lhs.substring(0, sp).trim();
            category = lhs.substring(sp + 1).trim();
            if (category.isEmpty()) category = "text";
        }

        MemoryService.Result r = MemoryService.remember(key, value, category, null);
        if (!r.ok) {
            throw new IOException("remember failed: " + r.message);
        }

        Log.info(LogSubsystem.RUNTIME, "remember (LLM): key='" + key
                + "', category='" + category + "', value_size=" + value.length()
                + (r.dbRegistered ? ", db_registered=true" : ""));

        StringBuilder sb = new StringBuilder();
        sb.append("=== MEMORY-WRITE START ===\n");
        sb.append("source: long-term-memory (write)\n");
        sb.append("key: ").append(key).append("\n");
        sb.append("category: ").append(category).append("\n");
        sb.append("value_size: ").append(value.length()).append(" chars\n");
        sb.append("embedding: ").append(
                        (r.entry != null && r.entry.embedding != null)
                                ? r.entry.embedding.length + "d"
                                : "none (search by text won't match this entry until re-embedding)")
                .append("\n");
        sb.append("status: stored\n");

        if ("db_connection".equalsIgnoreCase(category)) {
            DbConnectionInfo c = DbRegistry.get(key);
            if (r.dbRegistered && c != null) {
                sb.append("db_registered: yes (").append(c.effectiveType())
                        .append(", url=").append(c.url).append(")\n");
                sb.append("note: you may now call `query_database {connection:\"")
                        .append(key).append("\", \"sql\":\"…\"}` or `[FETCH] sql:")
                        .append(key).append(" …` directly.\n");
            } else {
                sb.append("db_registered: no — value must start with `jdbc:` ")
                        .append("(e.g. `jdbc:postgresql://host:5432/db user=x password=y`)\n");
            }
        }

        sb.append("=== MEMORY-WRITE END ===\n");
        return sb.toString();
    }

    @Override
    public String getName() {
        return "remember:<key> [<category>] = <value>";
    }

    @Override
    public String getDescription() {
        return "Store a key→value entry in long-term memory. Available to LLM only when "
                + "`allow_llm_memory_write=true`. Category=`db_connection` auto-registers the value "
                + "as a database connection in DbRegistry (value format: "
                + "`jdbc:<url> user=… password=… [type=…]`). Users should use `memory: remember ...`.";
    }
}