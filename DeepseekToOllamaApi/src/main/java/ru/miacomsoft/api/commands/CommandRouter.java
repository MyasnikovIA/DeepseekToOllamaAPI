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
 * tryExpandContext(input, fromLlm):
 *   - fromLlm=false — пользовательский ввод в чат; любой экспандер разрешён;
 *   - fromLlm=true  — директива [FETCH] от LLM; экспандер должен
 *                     вернуть allowedForLlm()=true, иначе — IOException.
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
            new CurlCommand(),
            new ExecCommand()           // ← новое
    );

    private CommandRouter() {}

    public static boolean tryExecute(HttpExchange ex, String lastUserText) throws IOException {
        if (lastUserText == null) return false;
        String trimmed = lastUserText.trim();
        if (trimmed.isEmpty()) return false;

        String lower = trimmed.toLowerCase(Locale.ROOT);

        if (lower.equals("/cancel") || lower.equals("/stop")) {
            RuntimeState.requestFetchCancel();
            CommandExecutor.killCurrent();
            respondWithText(ex, "🛑 Cancel requested (pending shell + active fetch).\n");
            return true;
        }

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

        for (Command cmd : COMMANDS) {
            if (cmd.matches(trimmed)) {
                cmd.execute(ex, trimmed);
                return true;
            }
        }
        return false;
    }

    /** Пользовательский ввод: все экспандеры разрешены. */
    public static String tryExpandContext(String input) throws IOException {
        return tryExpandContext(input, false);
    }

    /**
     * @param fromLlm true — вызов из [FETCH]-директивы (проверяется allowedForLlm);
     *                false — прямой ввод пользователя.
     */
    public static String tryExpandContext(String input, boolean fromLlm) throws IOException {
        if (input == null) return null;
        String trimmed = input.trim();
        if (trimmed.isEmpty()) return null;
        for (ContextExpander e : EXPANDERS) {
            if (e.matches(trimmed)) {
                if (fromLlm && !e.allowedForLlm()) {
                    throw new IOException("directive not allowed for LLM: " + trimmed
                            + " (check config.json)");
                }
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