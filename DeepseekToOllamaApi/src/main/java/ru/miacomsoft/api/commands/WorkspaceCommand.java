package ru.miacomsoft.api.commands;

import com.sun.net.httpserver.HttpExchange;
import ru.miacomsoft.api.core.RuntimeState;
import ru.miacomsoft.api.utils.Http;
import ru.miacomsoft.api.utils.SseWriter;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;

/**
 * Команда "workspace:" — управление рабочей директорией.
 *
 *   workspace:          — показать текущую рабочую директорию
 *   workspace: <path>   — установить новую рабочую директорию
 *   workspace: reset    — сбросить на значение из config.json
 */
public class WorkspaceCommand implements Command {

    @Override
    public boolean matches(String input) {
        String lower = input.toLowerCase(Locale.ROOT);
        return lower.equals("workspace") || lower.startsWith("workspace:");
    }

    @Override
    public void execute(HttpExchange ex, String input) throws IOException {
        String args = input.length() > 10 ? input.substring(10).trim() : "";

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

            if (args.isEmpty()) {
                String current = RuntimeState.getWorkspaceDir();
                String source = (RuntimeState.getWorkspaceDir().equals(ru.miacomsoft.api.utils.AppConfig.current().workspaceDir))
                        ? "config.json" : "runtime override";
                sse.textDelta("**Current workspace directory:** `" + current + "` *(source: " + source + ")*\n");
            } else if (args.equalsIgnoreCase("reset")) {
                RuntimeState.resetWorkspaceDir();
                sse.textDelta("✅ Workspace directory reset to config: `" + RuntimeState.getWorkspaceDir() + "`\n");
            } else {
                Path target = Paths.get(args).toAbsolutePath().normalize();
                if (!Files.exists(target)) {
                    Files.createDirectories(target);
                }
                if (!Files.isDirectory(target)) {
                    sse.textDelta("❌ Path exists but is not a directory: `" + target + "`\n");
                } else {
                    RuntimeState.setWorkspaceDir(target.toString());
                    sse.textDelta("✅ Workspace directory changed to: `" + target + "`\n");
                }
            }

            sse.finish("end_turn");
        } catch (Exception e) {
            sse.fail("workspace command failed: " + e.getMessage());
        }
    }

    @Override
    public String getName() {
        return "workspace: <path>";
    }

    @Override
    public String getDescription() {
        return "Manage the workspace directory used for creating files via `write:`. "
                + "`workspace:` shows the current path; `workspace: <path>` changes it; `workspace: reset` restores from config.";
    }
}