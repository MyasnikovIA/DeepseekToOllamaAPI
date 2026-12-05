package ru.miacomsoft.api.commands;

import com.sun.net.httpserver.HttpExchange;
import ru.miacomsoft.api.CommandExecutor;
import ru.miacomsoft.api.Http;
import ru.miacomsoft.api.SseWriter;

import java.io.IOException;
import java.io.OutputStream;
import java.util.Locale;

/**
 * Команда "shutdown:" — выключение компьютера.
 *
 *   shutdown:               — немедленно (60 сек по умолчанию на Windows)
 *   shutdown:now            — немедленно
 *   shutdown:<seconds>      — с задержкой (Windows: /t, Unix: минут)
 *   shutdown:cancel         — отменить запланированное выключение
 *
 * На Unix использует "sudo shutdown -h now": при отсутствии кешированных
 * sudo-credentials процесс напечатает "[sudo] password for ..." и уйдёт
 * в pending-сессию (см. CommandExecutor). Ответ приходит как
 * "[waiting for input...]" — следующее сообщение пользователя считается
 * паролем.
 */
public class ShutdownCommand implements Command {

    private static final long CMD_TIMEOUT_SECONDS = 30;

    @Override
    public boolean matches(String input) {
        String lower = input.toLowerCase(Locale.ROOT);
        return lower.equals("shutdown")
                || lower.equals("shutdown:")
                || lower.startsWith("shutdown:");
    }

    @Override
    public void execute(HttpExchange ex, String input) throws IOException {
        String arg = input.length() > 9 ? input.substring(9).trim() : "";
        String lowerArg = arg.toLowerCase(Locale.ROOT);

        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        boolean win = os.contains("win");
        boolean mac = os.contains("mac");

        String cmd;
        String userMsg;

        if (lowerArg.equals("cancel") || lowerArg.equals("abort")) {
            if (win) cmd = "shutdown /a";
            else if (mac) cmd = "sudo killall shutdown";
            else cmd = "sudo shutdown -c";
            userMsg = "Cancelling scheduled shutdown…";
        } else if (win) {
            long delay = parseDelay(arg);
            cmd = "shutdown /s /t " + delay;
            userMsg = "Shutting down in " + delay + " second(s)…";
        } else {
            // Linux / macOS. На Unix shutdown требует root — используем sudo.
            // CommandExecutor сам поймает password-prompt и уйдёт в pending.
            cmd = "sudo shutdown -h now";
            userMsg = "Shutting down now (sudo may ask for a password)…";
        }

        Http.setCors(ex);
        ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.getResponseHeaders().set("Connection", "keep-alive");
        ex.getResponseHeaders().set("X-Accel-Buffering", "no");
        ex.sendResponseHeaders(200, 0);

        OutputStream os2 = ex.getResponseBody();
        SseWriter sse = new SseWriter(os2);

        try {
            sse.startMessage("system");
            sse.textDelta("```text\n" + userMsg + "\n$ " + cmd + "\n```\n");

            CommandExecutor.execute(cmd, CMD_TIMEOUT_SECONDS, sse::textDelta, sse::isClosed);

            sse.finish("end_turn");
        } catch (Exception e) {
            sse.fail("Shutdown command failed: " + e.getMessage());
        }
    }

    @Override
    public String getName() {
        return "shutdown:<now|N|cancel>";
    }

    @Override
    public String getDescription() {
        return "Power off the machine. `shutdown:` or `shutdown:now` — immediate; "
                + "`shutdown:<seconds>` — delayed; `shutdown:cancel` — cancel. "
                + "On Unix requires sudo password (fed as next message).";
    }

    private static long parseDelay(String arg) {
        if (arg.isEmpty() || arg.equalsIgnoreCase("now")) return 0L;
        try {
            long v = Long.parseLong(arg);
            return Math.max(0L, v);
        } catch (NumberFormatException e) {
            return 0L;
        }
    }
}