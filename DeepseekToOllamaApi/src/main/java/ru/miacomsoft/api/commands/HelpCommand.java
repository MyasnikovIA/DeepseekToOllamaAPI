package ru.miacomsoft.api.commands;

import com.sun.net.httpserver.HttpExchange;
import ru.miacomsoft.api.Http;
import ru.miacomsoft.api.RuntimeState;
import ru.miacomsoft.api.SseWriter;

import java.io.IOException;
import java.io.OutputStream;
import java.util.List;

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

    private String buildHelpText() {
        StringBuilder sb = new StringBuilder();
        sb.append("### Commands\n\n");
        sb.append("| Command | Description |\n");
        sb.append("|---|---|\n");

        List<Command> commands = CommandRouter.getCommands();
        for (Command cmd : commands) {
            sb.append("| `").append(cmd.getName()).append("` | ")
                    .append(cmd.getDescription()).append(" |\n");
        }

        sb.append("\n### Context expanders (inject content into chat for the LLM)\n\n");
        sb.append("| Command | Description |\n");
        sb.append("|---|---|\n");
        List<ContextExpander> expanders = CommandRouter.getExpanders();
        for (ContextExpander e : expanders) {
            sb.append("| `").append(e.getName()).append("` | ")
                    .append(e.getDescription()).append(" |\n");
        }

        sb.append("\n**Path prefixes for `read:` / `readdir:`:**\n");
        sb.append("- `path` or `./path` — relative to working directory (see `cd:`)\n");
        sb.append("- `~/path` — relative to user home\n");
        sb.append("- `/abs/path` or `c:\\abs\\path` — absolute\n");
        sb.append("- `@path` or `@../path` — relative to the **directory of the last read file** ")
                .append("(tracked automatically; used to follow references found inside another file)\n");

        sb.append("\n**Context expanders: putting a follow-up on the second line**\n");
        sb.append("```\nread:src/Main.java\nОбъясни этот код\n```\n");
        sb.append("```\ncurl: -H \"Accept: application/json\" https://api.example.com/v1/items\n")
                .append("Опиши структуру ответа\n```\n");

        sb.append("\n**Security:** `curl:` args are embedded into the LLM context. ")
                .append("For requests with secrets (Bearer tokens, passwords, `-u user:pass`), ")
                .append("use `sh:curl ...` — terminal command output does NOT go to the LLM.\n");

        sb.append("\n**Note:** In Embedding mode (when a model like `nomic-embed-text` is active), ")
                .append("any text sent will be converted to a vector of numbers.\n");

        String activeModel = RuntimeState.getActiveModel();
        sb.append("\n**Current model:** `").append(activeModel).append("`")
                .append(RuntimeState.isEmbeddingMode() ? " (Embedding mode)" : "");
        sb.append("\n**Working directory:** `").append(RuntimeState.getWorkingDirectory()).append("`");
        String lastDir = RuntimeState.getLastReadDirectory();
        if (lastDir != null) {
            sb.append("\n**Last read directory:** `").append(lastDir).append("`")
                    .append(" *(base for `@` paths)*");
        }
        return sb.toString();
    }
}