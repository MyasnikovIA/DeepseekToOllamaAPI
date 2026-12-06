package ru.miacomsoft.api.commands;

import com.sun.net.httpserver.HttpExchange;
import ru.miacomsoft.api.utils.Http;
import ru.miacomsoft.api.core.RuntimeState;
import ru.miacomsoft.api.utils.SseWriter;

import java.io.IOException;
import java.io.OutputStream;
import java.util.Locale;
import java.util.Map;

/**
 * Команда "macro:" — именованные псевдонимы, раскрываемые в текст
 * и повторно маршрутизируемые через CommandRouter.
 *
 *   macro:                       — синоним "macro: list"
 *   macro: list                  — таблица всех макросов
 *   macro: show <name>           — определение, без раскрытия
 *   macro: set <name> <value>    — создать/перезаписать
 *   macro: delete <name>         — удалить (также "remove")
 *   macro: <name>                — раскрыть; если результат — команда,
 *                                  управление уходит в неё; иначе текст
 *                                  отдаётся как обычный ответ.
 *
 * Определения хранятся в RuntimeState (in-memory, сбрасываются при рестарте).
 *
 * Защита от рекурсии: ThreadLocal<Integer> EXPANSION_DEPTH.
 * Лимит — MAX_DEPTH. При превышении клиент получает ошибку.
 */
public class MacroCommand implements Command {

    private static final int MAX_DEPTH = 5;

    /** Глубина раскрытия для текущего потока; 0 — верхний уровень. */
    private static final ThreadLocal<Integer> EXPANSION_DEPTH = ThreadLocal.withInitial(() -> 0);

    @Override
    public boolean matches(String input) {
        String lower = input.toLowerCase(Locale.ROOT);
        return lower.equals("macro")
                || lower.equals("macro:")
                || lower.startsWith("macro: ");
    }

    @Override
    public void execute(HttpExchange ex, String input) throws IOException {
        // args = всё после "macro:"
        String args = input.length() > 6 ? input.substring(6).trim() : "";
        String lowerArgs = args.toLowerCase(Locale.ROOT);

        if (args.isEmpty() || lowerArgs.equals("list")) {
            respondWithText(ex, buildListText());
            return;
        }
        if (lowerArgs.startsWith("show ")) {
            String name = args.substring(5).trim();
            respondWithText(ex, buildShowText(name));
            return;
        }
        if (lowerArgs.startsWith("set ")) {
            String rest = args.substring(4).trim();
            int sp = rest.indexOf(' ');
            if (sp <= 0) {
                respondWithText(ex, "❌ Usage: `macro: set <name> <value>`\n");
                return;
            }
            String name = rest.substring(0, sp).trim();
            String value = rest.substring(sp + 1).trim();
            RuntimeState.setMacro(name, value);
            respondWithText(ex, "✅ Macro `" + name + "` set to: `" + escape(value) + "`\n");
            return;
        }
        if (lowerArgs.startsWith("delete ") || lowerArgs.startsWith("remove ")) {
            int prefixLen = lowerArgs.startsWith("delete ") ? 7 : 7; // оба по 7
            String name = args.substring(prefixLen).trim();
            String prev = RuntimeState.removeMacro(name);
            if (prev == null) {
                respondWithText(ex, "❌ Macro not found: `" + name + "`\n");
            } else {
                respondWithText(ex, "✅ Macro `" + name + "` removed (was: `" + escape(prev) + "`).\n");
            }
            return;
        }

        // Иначе — раскрытие: macro: <name> [<extra args>]
        String name = args;
        int sp = args.indexOf(' ');
        String extra = "";
        if (sp > 0) {
            name = args.substring(0, sp).trim();
            extra = args.substring(sp + 1).trim();
        }

        String expansion = RuntimeState.getMacro(name);
        if (expansion == null) {
            respondWithText(ex, "❌ Macro not found: `" + name + "`\n"
                    + "Define one with `macro: set " + name + " <value>`, "
                    + "or list existing macros with `macro: list`.\n");
            return;
        }

        if (!extra.isEmpty()) {
            expansion = expansion + " " + extra;
        }

        int depth = EXPANSION_DEPTH.get();
        if (depth >= MAX_DEPTH) {
            respondWithText(ex, "❌ Macro expansion depth limit reached (" + MAX_DEPTH
                    + "). Possible cycle involving `" + name + "`.\n");
            return;
        }

        // Пробуем маршрутизировать раскрытие как команду.
        // Target-команда сама откроет SSE-поток, если совпадёт.
        EXPANSION_DEPTH.set(depth + 1);
        try {
            if (CommandRouter.tryExecute(ex, expansion)) {
                return;
            }
        } finally {
            EXPANSION_DEPTH.set(depth);
        }

        // Не команда — просто отдаём раскрытый текст.
        respondWithText(ex, expansion);
    }

    @Override
    public String getName() {
        return "macro: <subcommand>";
    }

    @Override
    public String getDescription() {
        return "Aliases expandable to commands or text: `macro: list`, `macro: show <name>`, "
                + "`macro: set <name> <value>`, `macro: delete <name>`, `macro: <name>`.";
    }

    // ============================================================
    //  Вывод
    // ============================================================

    private static void respondWithText(HttpExchange ex, String text) throws IOException {
        Http.setCors(ex);
        ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.getResponseHeaders().set("Connection", "keep-alive");
        ex.getResponseHeaders().set("X-Accel-Buffering", "no");
        ex.sendResponseHeaders(200, 0);

        OutputStream os = ex.getResponseBody();
        SseWriter sse = new SseWriter(os);
        try {
            sse.startMessage("system");
            sse.textDelta(text);
            sse.finish("end_turn");
        } catch (Exception e) {
            sse.fail("Macro command failed: " + e.getMessage());
        }
    }

    private String buildListText() {
        Map<String, String> macros = RuntimeState.getMacros();
        if (macros.isEmpty()) {
            return "*(no macros defined)*\n\n"
                    + "Create one with `macro: set <name> <value>`, e.g.\n"
                    + "`macro: set today sh: date`\n"
                    + "Then invoke with `macro: today`.\n";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("**Macros:** ").append(macros.size()).append("\n\n");
        sb.append("| name | value |\n");
        sb.append("|---|---|\n");

        // Стабильный порядок вывода
        macros.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(e -> sb.append("| `").append(e.getKey())
                        .append("` | `").append(escape(e.getValue()))
                        .append("` |\n"));

        sb.append("\nInvoke with `macro: <name>`. Details: `macro: show <name>`.\n");
        return sb.toString();
    }

    private String buildShowText(String name) {
        if (name.isEmpty()) {
            return "❌ Usage: `macro: show <name>`\n";
        }
        String value = RuntimeState.getMacro(name);
        if (value == null) {
            return "❌ Macro not found: `" + name + "`\n";
        }
        return "**Macro `" + name + "`**\n\n```\n" + value + "\n```\n";
    }

    /** Экранирует backtick и вертикальную черту, чтобы не ломать Markdown-таблицу. */
    private static String escape(String s) {
        if (s == null) return "";
        return s.replace("`", "\\`").replace("|", "\\|");
    }
}