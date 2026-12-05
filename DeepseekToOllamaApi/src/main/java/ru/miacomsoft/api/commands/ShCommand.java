package ru.miacomsoft.api.commands;

import com.sun.net.httpserver.HttpExchange;
import ru.miacomsoft.api.CommandExecutor;
import ru.miacomsoft.api.Http;
import ru.miacomsoft.api.SseWriter;

import java.io.IOException;
import java.io.OutputStream;

/**
 * Команда "sh: <cmd>" / "cmd: <cmd>" — выполнение консольной команды.
 * "sh: kill" / "sh: stop" — принудительная остановка текущей команды.
 */
public class ShCommand implements Command {

    private static final long CMD_TIMEOUT_SECONDS = 300;

    @Override
    public boolean matches(String input) {
        String lower = input.toLowerCase();
        return lower.startsWith("sh:") || lower.startsWith("cmd:");
    }

    @Override
    public void execute(HttpExchange ex, String input) throws IOException {
        // Отрезаем префикс "sh:" или "cmd:" (ровно 4 символа)
        String command = input.substring(4).trim();

        if (command.equalsIgnoreCase("kill") || command.equalsIgnoreCase("stop")) {
            CommandExecutor.killCurrent();
        }

        System.out.println("[CMD] Executing: " + command);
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

            if (command.equalsIgnoreCase("kill") || command.equalsIgnoreCase("stop")) {
                sse.textDelta("```text\n[Previous process killed]\n```");
            } else {
                sse.textDelta("```bash\n");
                CommandExecutor.execute(command, CMD_TIMEOUT_SECONDS, sse::textDelta, sse::isClosed);
                sse.textDelta("\n```");
            }

            sse.finish("end_turn");
        } catch (Exception e) {
            sse.fail("Command execution failed: " + e.getMessage());
        }
    }

    @Override
    public String getName() {
        return "sh: <cmd> / cmd: <cmd>";
    }

    @Override
    public String getDescription() {
        return "Execute a system command (e.g., `sh: ls -la`). "
                + "Use `sh: kill` / `sh: stop` to force stop the currently running command.";
    }
}