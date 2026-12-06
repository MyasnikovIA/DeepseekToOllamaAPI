package ru.miacomsoft.api.commands;

import com.sun.net.httpserver.HttpExchange;
import ru.miacomsoft.api.utils.AppConfig;
import ru.miacomsoft.api.utils.Http;
import ru.miacomsoft.api.core.RuntimeState;
import ru.miacomsoft.api.utils.SseWriter;

import java.io.IOException;
import java.io.OutputStream;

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
        for (Command cmd : CommandRouter.getCommands()) {
            sb.append("| `").append(cmd.getName()).append("` | ")
                    .append(cmd.getDescription()).append(" |\n");
        }

        sb.append("\n### Context expanders\n\n");
        sb.append("| Command | User sees? | LLM sees? | LLM may call? | Description |\n");
        sb.append("|---|---|---|---|---|\n");
        for (ContextExpander e : CommandRouter.getExpanders()) {
            sb.append("| `").append(e.getName()).append("` | ")
                    .append(e.visibleToUser() ? "✅ streamed" : "❌ (only `✅ Got N chars`)").append(" | ")
                    .append("✅ in history").append(" | ")
                    .append(e.allowedForLlm() ? "✅" : "❌").append(" | ")
                    .append(e.getDescription()).append(" |\n");
        }

        sb.append("\n**Видимость — что куда попадает:**\n");
        sb.append("- `read:` / `readdir:` / `curl:` — контент идёт ТОЛЬКО в контекст LLM. ")
                .append("Пользователь видит короткий прогресс (`⏳` + `✅ Got N chars`).\n");
        sb.append("- `exec:` / `show:` / `write:` / `delete:` — контент стримится в чат пользователю И записывается ")
                .append("в историю LLM, поэтому учитывается во всех дальнейших ответах.\n");
        sb.append("- `sh:` — интерактивный терминал, вывод виден только пользователю ")
                .append("(в LLM НЕ идёт).\n");

        sb.append("\n### Workspace & File Creation\n\n");
        sb.append("- **Workspace directory:** `").append(cfg.workspaceDir).append("`\n");
        sb.append("  *(Все относительные пути при создании файлов через `write:` будут созданы здесь)*\n\n");

        if (!cfg.namedDirectories.isEmpty()) {
            sb.append("- **Named directories:**\n");
            for (int i = 0; i < cfg.namedDirectories.length(); i++) {
                var d = cfg.namedDirectories.optJSONObject(i);
                if (d != null) {
                    sb.append("  - `@").append(d.optString("name")).append("/` → `").append(d.optString("path")).append("`\n");
                }
            }
        } else {
            sb.append("- **Named directories:** *(none configured)*\n");
        }
        sb.append("\n**Примеры создания файлов:**\n");
        sb.append("```text\n");
        sb.append("write:src/Main.java\n");
        sb.append("public class Main { ... }\n");
        sb.append("```\n");
        sb.append("```text\n");
        sb.append("write:@web/index.html\n");
        sb.append("<html><body>...</body></html>\n");
        sb.append("```\n");

        sb.append("\n### LLM self-fetch\n\n");
        if (cfg.allowLlmFetch) {
            sb.append("- status: ✅ enabled (`allow_llm_fetch=true`)\n");
            sb.append("- max iterations: ").append(cfg.maxFetchIterations).append("\n");
            sb.append("- `exec:` for LLM: ")
                    .append(cfg.allowLlmExec ? "✅ enabled" : "❌ disabled (`allow_llm_exec=false`)")
                    .append("\n");
            sb.append("- `write:` for LLM: ")
                    .append(cfg.allowLlmWrite ? "✅ enabled" : "❌ disabled (`allow_llm_write=false`)")
                    .append("\n");
            sb.append("- shown as: `⏳ Refinement N/M` → `⏳ <cmd>` → `✅/❌`\n");
            sb.append("- interrupt: `/cancel`\n");
        } else {
            sb.append("- status: ❌ disabled (`allow_llm_fetch=false`)\n");
        }

        sb.append("\n**Follow-up on the second line:**\n");
        sb.append("```\nexec:ls -la\nЧто здесь лежит?\n```\n");
        sb.append("```\nshow:src/Main.java\nОбъясни этот код\n```\n");
        sb.append("```\nread:src/Main.java\nОбъясни этот код\n```\n");

        String activeModel = RuntimeState.getActiveModel();
        sb.append("\n**Current model:** `").append(activeModel).append("`")
                .append(RuntimeState.isEmbeddingMode() ? " (Embedding mode)" : "");
        sb.append("\n**Working directory:** `").append(RuntimeState.getWorkingDirectory()).append("`");
        String lastDir = RuntimeState.getLastReadDirectory();
        if (lastDir != null) {
            sb.append("\n**Last read directory:** `").append(lastDir).append("` *(base for `@` paths)*");
        }
        return sb.toString();
    }
}