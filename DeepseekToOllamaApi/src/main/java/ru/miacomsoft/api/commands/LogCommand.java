package ru.miacomsoft.api.commands;

import com.sun.net.httpserver.HttpExchange;
import ru.miacomsoft.api.utils.Http;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;
import ru.miacomsoft.api.utils.SseWriter;

import java.io.IOException;
import java.io.OutputStream;
import java.util.Locale;

/**
 * Команда "log:" — управление уровнями логирования по подсистемам без рестарта.
 *
 *   log:                     — синоним "log: list"
 *   log: list                — таблица текущих уровней
 *   log: on <SUB>            — включить INFO для подсистемы
 *   log: off <SUB>           — выключить (OFF)
 *   log: debug <SUB>         — установить DEBUG
 *   log: set <SUB> <LEVEL>   — произвольный уровень (OFF/ERROR/WARN/INFO/DEBUG)
 *   log: only <SUB>          — оставить только <SUB> в INFO, остальные — OFF
 *   log: all                 — вернуть всё в INFO
 *   log: silent              — выключить всё (OFF)
 *   log: reset               — синоним "log: all"
 *
 * Диагностика LLM-fetch идёт в подсистему MSG (там же, где обычный поток
 * ответа), а также в RUNTIME (токен отмены) и URL (curl). Включение:
 *   log: debug msg
 *   log: debug url
 *
 * <SUB> регистронезависим (msg / Msg / MSG). Неизвестная подсистема → ошибка.
 */
public class LogCommand implements Command {

    @Override
    public boolean matches(String input) {
        String lower = input.toLowerCase(Locale.ROOT);
        return lower.equals("log")
                || lower.equals("log:")
                || lower.startsWith("log: ");
    }

    @Override
    public void execute(HttpExchange ex, String input) throws IOException {
        String args = input.length() > 4 ? input.substring(4).trim() : "";
        String lowerArgs = args.toLowerCase(Locale.ROOT);

        if (args.isEmpty() || lowerArgs.equals("list")) {
            respondWithText(ex, buildListText());
            return;
        }
        if (lowerArgs.equals("all") || lowerArgs.equals("reset")) {
            Log.resetAll();
            respondWithText(ex, "✅ All subsystems → INFO.\n\n" + buildListText());
            return;
        }
        if (lowerArgs.equals("silent")) {
            Log.disableAll();
            respondWithText(ex, "✅ All subsystems → OFF.\n\n" + buildListText());
            return;
        }
        if (lowerArgs.startsWith("on ")) {
            applyLevel(ex, args.substring(3).trim(), Log.Level.INFO);
            return;
        }
        if (lowerArgs.startsWith("off ")) {
            applyLevel(ex, args.substring(4).trim(), Log.Level.OFF);
            return;
        }
        if (lowerArgs.startsWith("debug ")) {
            applyLevel(ex, args.substring(6).trim(), Log.Level.DEBUG);
            return;
        }
        if (lowerArgs.startsWith("set ")) {
            String rest = args.substring(4).trim();
            int sp = rest.indexOf(' ');
            if (sp <= 0) {
                respondWithText(ex, "❌ Usage: `log: set <SUB> <LEVEL>`\n");
                return;
            }
            String subRaw = rest.substring(0, sp).trim();
            String lvlRaw = rest.substring(sp + 1).trim();
            LogSubsystem sub = parseSub(subRaw);
            Log.Level lvl = Log.Level.parse(lvlRaw);
            if (sub == null) {
                respondWithText(ex, "❌ Unknown subsystem: `" + subRaw + "`.\n"
                        + "Available: " + listSubsystems() + "\n");
                return;
            }
            if (lvl == null) {
                respondWithText(ex, "❌ Unknown level: `" + lvlRaw + "`.\n"
                        + "Available: OFF, ERROR, WARN, INFO, DEBUG\n");
                return;
            }
            Log.setLevel(sub, lvl);
            respondWithText(ex, "✅ `" + sub + "` → " + lvl + ".\n");
            return;
        }
        if (lowerArgs.startsWith("only ")) {
            String subRaw = args.substring(5).trim();
            LogSubsystem sub = parseSub(subRaw);
            if (sub == null) {
                respondWithText(ex, "❌ Unknown subsystem: `" + subRaw + "`.\n"
                        + "Available: " + listSubsystems() + "\n");
                return;
            }
            Log.disableAll();
            Log.setLevel(sub, Log.Level.INFO);
            respondWithText(ex, "✅ Only `" + sub + "` is enabled (INFO); others OFF.\n\n"
                    + buildListText());
            return;
        }

        respondWithText(ex, "❌ Unknown subcommand.\n"
                + "Try: `log: list`, `log: on <SUB>`, `log: off <SUB>`, `log: debug <SUB>`, "
                + "`log: set <SUB> <LEVEL>`, `log: only <SUB>`, `log: all`, `log: silent`.\n");
    }

    @Override
    public String getName() {
        return "log: <subcommand>";
    }

    @Override
    public String getDescription() {
        return "Manage per-subsystem log levels at runtime. Also controls [FETCH]-orchestrator "
                + "debug output (subsystem MSG for iterations/directives, URL for curl, "
                + "RUNTIME for cancel token). Use `log: debug msg` to see fetch activity.";
    }

    // ============================================================
    //  Помощники
    // ============================================================

    private void applyLevel(HttpExchange ex, String subRaw, Log.Level level) throws IOException {
        LogSubsystem sub = parseSub(subRaw);
        if (sub == null) {
            respondWithText(ex, "❌ Unknown subsystem: `" + subRaw + "`.\n"
                    + "Available: " + listSubsystems() + "\n");
            return;
        }
        Log.setLevel(sub, level);
        respondWithText(ex, "✅ `" + sub + "` → " + level + ".\n");
    }

    private static LogSubsystem parseSub(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return LogSubsystem.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String listSubsystems() {
        StringBuilder sb = new StringBuilder();
        for (LogSubsystem s : LogSubsystem.values()) {
            if (sb.length() > 0) sb.append(", ");
            sb.append('`').append(s).append('`');
        }
        return sb.toString();
    }

    private static String buildListText() {
        StringBuilder sb = new StringBuilder();
        sb.append("**Log levels**\n\n");
        sb.append("| subsystem | level |\n");
        sb.append("|---|---|\n");
        for (LogSubsystem s : LogSubsystem.values()) {
            sb.append("| `").append(s).append("` | ")
                    .append(Log.getLevel(s)).append(" |\n");
        }
        return sb.toString();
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
            sse.fail("Log command failed: " + e.getMessage());
        }
    }
}