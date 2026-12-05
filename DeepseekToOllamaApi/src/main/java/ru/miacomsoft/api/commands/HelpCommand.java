package ru.miacomsoft.api.commands;

import com.sun.net.httpserver.HttpExchange;
import ru.miacomsoft.api.Http;
import ru.miacomsoft.api.RuntimeState;
import ru.miacomsoft.api.SseWriter;

import java.io.IOException;
import java.io.OutputStream;
import java.util.List;

/**
 * Команда "help" — выводит список всех зарегистрированных команд.
 *
 * Таблица генерируется динамически из CommandRouter.getCommands(),
 * поэтому новые команды появляются в help автоматически.
 */
public class HelpCommand implements Command {

    @Override
    public boolean matches(String input) {
        String lower = input.toLowerCase();
        return lower.equals("help")
                || lower.equals("help:")
                || lower.startsWith("help ");
    }

    @Override
    public void execute(HttpExchange ex, String input) throws IOException {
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
            sse.textDelta(buildHelpText());
            sse.finish("end_turn");
        } catch (Exception e) {
            sse.fail("Help command failed: " + e.getMessage());
        }
    }

    @Override
    public String getName() {
        return "help";
    }

    @Override
    public String getDescription() {
        return "Show this help message";
    }

    /**
     * Строит Markdown-таблицу из всех команд, зарегистрированных в CommandRouter.
     */
    private String buildHelpText() {
        StringBuilder sb = new StringBuilder();
        sb.append("### Available Commands\n\n");
        sb.append("| Command | Description |\n");
        sb.append("|---|---|\n");

        List<Command> commands = CommandRouter.getCommands();
        for (Command cmd : commands) {
            sb.append("| `").append(cmd.getName()).append("` | ")
                    .append(cmd.getDescription()).append(" |\n");
        }

        sb.append("\n**Note:** In Embedding mode (when a model like `nomic-embed-text` is active), ")
                .append("any text sent will be converted to a vector of numbers.\n");

        String activeModel = RuntimeState.getActiveModel();
        sb.append("\n**Current model:** `").append(activeModel).append("`")
                .append(RuntimeState.isEmbeddingMode() ? " (Embedding mode)" : "");

        return sb.toString();
    }
}