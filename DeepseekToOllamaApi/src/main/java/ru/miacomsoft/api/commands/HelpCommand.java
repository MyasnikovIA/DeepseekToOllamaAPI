package ru.miacomsoft.api.commands;

import com.sun.net.httpserver.HttpExchange;
import ru.miacomsoft.api.AppConfig;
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
        AppConfig cfg = AppConfig.current();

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
        sb.append("| Command | Description | LLM can call? |\n");
        sb.append("|---|---|---|\n");
        List<ContextExpander> expanders = CommandRouter.getExpanders();
        for (ContextExpander e : expanders) {
            sb.append("| `").append(e.getName()).append("` | ")
                    .append(e.getDescription()).append(" | ")
                    .append(e.allowedForLlm() ? "✅" : "❌").append(" |\n");
        }

        sb.append("\n### LLM self-fetch (automatic refinement)\n\n");
        if (cfg.allowLlmFetch) {
            sb.append("- status: ✅ enabled (`allow_llm_fetch=true`)\n");
            sb.append("- the LLM may emit `[FETCH] <cmd>` lines on its own — the server executes them, ")
                    .append("appends the results as `[system: automatic refinement]`, and calls the LLM again\n");
            sb.append("- max iterations: ").append(cfg.maxFetchIterations).append("\n");
            sb.append("- `exec:` for LLM: ")
                    .append(cfg.allowLlmExec ? "✅ enabled (`allow_llm_exec=true`)" : "❌ disabled (`allow_llm_exec=false`)")
                    .append("\n");
            sb.append("- shown in chat as: `⏳ Refinement N/M` → `⏳ <cmd>` → `✅/❌`\n");
            sb.append("- interrupt with `/cancel` (pending shell + fetch both abort)\n");
        } else {
            sb.append("- status: ❌ disabled (`allow_llm_fetch=false` in config.json)\n");
        }

        sb.append("\n**`exec:` vs `sh:`**\n");
        sb.append("- `exec:<cmd>` — runs non-interactively, output goes into LLM context ")
                .append("(same as `read:` / `curl:`); stdin closed, so `sudo`/`ssh` will fail\n");
        sb.append("- `sh:<cmd>` — interactive-friendly, output visible to you only; ")
                .append("supports password prompts, `sudo su`, etc.\n");

        sb.append("\n**Path prefixes for `read:` / `readdir:`:**\n");
        sb.append("- `path` or `./path` — relative to working directory (see `cd:`)\n");
        sb.append("- `~/path` — relative to user home\n");
        sb.append("- `/abs/path` or `c:\\abs\\path` — absolute\n");
        sb.append("- `@path` or `@../path` — relative to the **directory of the last read file**\n");

        sb.append("\n**Follow-up on the second line:**\n");
        sb.append("```\nread:src/Main.java\nОбъясни этот код\n```\n");
        sb.append("```\nexec:ls -la\nЧто здесь лежит?\n```\n");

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