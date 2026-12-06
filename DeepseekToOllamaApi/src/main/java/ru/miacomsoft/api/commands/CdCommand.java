package ru.miacomsoft.api.commands;

import com.sun.net.httpserver.HttpExchange;
import ru.miacomsoft.api.utils.Http;
import ru.miacomsoft.api.core.RuntimeState;
import ru.miacomsoft.api.utils.SseWriter;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Команда "cd:<path>" — переключение текущего рабочего каталога.
 *
 *   cd:                      — показать текущий каталог
 *   cd:c:\games\             — перейти в каталог (Windows)
 *   cd:/home/var/            — перейти в каталог (Linux/macOS)
 *   cd:..                    — подняться на уровень выше
 *   cd:~                     — домашний каталог пользователя
 *
 * Относительные пути разрешаются от текущего рабочего каталога.
 * После успешного переключения все последующие "sh:"/"cmd:" выполняются
 * уже в новом каталоге (см. CommandExecutor).
 */
public class CdCommand implements Command {

    @Override
    public boolean matches(String input) {
        String lower = input.toLowerCase();
        return lower.equals("cd")
                || lower.equals("cd:")
                || lower.startsWith("cd:");
    }

    @Override
    public void execute(HttpExchange ex, String input) throws IOException {
        // "cd:" — 3 символа
        String arg = input.length() > 3 ? input.substring(3).trim() : "";
        String text = changeDirectory(arg);
        respondWithText(ex, text);
    }

    @Override
    public String getName() {
        return "cd:<path>";
    }

    @Override
    public String getDescription() {
        return "Change the working directory used by `sh:` / `cmd:`. "
                + "Use bare `cd:` to show the current directory.";
    }

    private String changeDirectory(String arg) {
        String current = RuntimeState.getWorkingDirectory();

        if (arg.isEmpty()) {
            return "**Current working directory:** `" + current + "`\n";
        }

        // ~ → user.home, ~/foo → user.home/foo
        if (arg.equals("~") || arg.startsWith("~/") || arg.startsWith("~\\")) {
            String home = System.getProperty("user.home", "");
            arg = arg.length() <= 1 ? home : home + arg.substring(1);
        }

        Path target = Paths.get(arg);
        if (!target.isAbsolute()) {
            target = Paths.get(current).resolve(arg);
        }

        try {
            target = target.normalize().toRealPath();
        } catch (IOException e) {
            return "❌ Cannot resolve path `" + arg + "`: " + e.getMessage() + "\n"
                    + "**Current working directory:** `" + current + "`\n";
        }

        if (!Files.isDirectory(target)) {
            return "❌ Not a directory: `" + target + "`\n"
                    + "**Current working directory:** `" + current + "`\n";
        }

        RuntimeState.setWorkingDirectory(target.toString());
        return "✅ Working directory changed to: `" + target + "`\n";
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
            sse.fail("cd failed: " + e.getMessage());
        }
    }
}