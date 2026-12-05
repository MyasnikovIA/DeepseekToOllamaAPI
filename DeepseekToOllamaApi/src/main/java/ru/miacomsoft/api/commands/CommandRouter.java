package ru.miacomsoft.api.commands;

import com.sun.net.httpserver.HttpExchange;
import ru.miacomsoft.api.CommandExecutor;
import ru.miacomsoft.api.Http;
import ru.miacomsoft.api.RuntimeState;
import ru.miacomsoft.api.SseWriter;

import java.io.IOException;
import java.io.OutputStream;
import java.util.List;
import java.util.Locale;

/**
 * Центральный реестр команд и контекст-экспандеров.
 *
 * Порядок обработки входящего сообщения:
 *   1. /cancel, /stop — универсальная остановка (pending shell + fetch-цикл).
 *   2. Pending-сессия (sudo-пароль / интерактивный shell).
 *   3. Терминальные команды (help, sh:, cd:, ...).
 *   4. Если до этого не сработало — handler пробует tryExpandContext()
 *      (read:, readdir:, curl:) и идёт в LLM.
 */
public final class CommandRouter {

    private static final List<Command> COMMANDS = List.of(
            new HelpCommand(),
            new ShCommand(),
            new CdCommand(),
            new ShutdownCommand(),
            new UrlCommand(),
            new ModelCommand(),
            new FileCommand(),
            new SysCommand(),
            new MacroCommand(),
            new LogCommand()
    );

    private static final List<ContextExpander> EXPANDERS = List.of(
            new ReadCommand(),
            new ReadDirCommand(),
            new CurlCommand()
    );

    private CommandRouter() {}

    public static boolean tryExecute(HttpExchange ex, String lastUserText) throws IOException {
        if (lastUserText == null) return false;
        String trimmed = lastUserText.trim();
        if (trimmed.isEmpty()) return false;

        // ---------- 1. Универсальная отмена ----------
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.equals("/cancel") || lower.equals("/stop")) {
            RuntimeState.requestFetchCancel();
            CommandExecutor.killCurrent();
            respondWithText(ex, "🛑 Cancel requested (pending shell + active fetch).\n");
            return true;
        }

        // ---------- 2. Pending session ----------
        if (CommandExecutor.hasPendingSession()) {
            boolean killAlias = lower.equals("sh:kill") || lower.equals("sh:stop")
                    || lower.equals("cmd:kill") || lower.equals("cmd:stop");
            if (killAlias) {
                CommandExecutor.killCurrent();
                respondWithText(ex, "✅ Pending process killed.\n");
            } else {
                executePendingInput(ex, trimmed);
            }
            return true;
        }

        // ---------- 3. Regular commands ----------
        for (Command cmd : COMMANDS) {
            if (cmd.matches(trimmed)) {
                cmd.execute(ex, trimmed);
                return true;
            }
        }
        return false;
    }

    public static String tryExpandContext(String input) throws IOException {
        if (input == null) return null;
        String trimmed = input.trim();
        if (trimmed.isEmpty()) return null;
        for (ContextExpander e : EXPANDERS) {
            if (e.matches(trimmed)) {
                return e.expand(trimmed);
            }
        }
        return null;
    }

    public static List<Command> getCommands() { return COMMANDS; }
    public static List<ContextExpander> getExpanders() { return EXPANDERS; }

    private static void executePendingInput(HttpExchange ex, String input) throws IOException {
        Http.setCors(ex);
        ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.getResponseHeaders().set("Connection", "keep-alive");
        ex.getResponseHeaders().set("X-Accel-Buffering", "no");
        ex.sendResponseHeaders(200, 0);

        OutputStream os = ex.getResponseBody();
        SseWriter sse = new SseWriter(os);

        try {
            sse.startMessage("terminal");
            sse.textDelta("```bash\n");
            CommandExecutor.resumeWithInput(input, sse::textDelta, sse::isClosed);
            sse.textDelta("\n```");
            sse.finish("end_turn");
        } catch (Exception e) {
            sse.fail("input failed: " + e.getMessage());
        }
    }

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
            sse.fail("router error: " + e.getMessage());
        }
    }
}