package ru.miacomsoft.api.commands;

import com.sun.net.httpserver.HttpExchange;
import ru.miacomsoft.api.AppConfig;
import ru.miacomsoft.api.Http;
import ru.miacomsoft.api.OllamaClient;
import ru.miacomsoft.api.RuntimeState;
import ru.miacomsoft.api.SseWriter;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;

/**
 * Команда "sys:" — диагностика окружения без побочных эффектов.
 *
 *   sys:            — все разделы
 *   sys: os         — ОС
 *   sys: java       — JVM
 *   sys: ollama     — URL, модель, режим, доступность
 *   sys: mem        — heap
 *   sys: time       — аптайм, текущее время
 *
 * Только читает состояние; не мутирует ни RuntimeState, ни FileRegistry,
 * ни конфиг.
 */
public class SysCommand implements Command {

    @Override
    public boolean matches(String input) {
        String lower = input.toLowerCase(Locale.ROOT);
        return lower.equals("sys")
                || lower.equals("sys:")
                || lower.startsWith("sys: ");
    }

    @Override
    public void execute(HttpExchange ex, String input) throws IOException {
        String args = input.length() > 4 ? input.substring(4).trim() : "";
        String lowerArgs = args.toLowerCase(Locale.ROOT);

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

            String text;
            if (args.isEmpty()) {
                text = sectionOs() + "\n" + sectionJava() + "\n" + sectionOllama()
                        + "\n" + sectionMem() + "\n" + sectionTime();
            } else if (lowerArgs.equals("os")) {
                text = sectionOs();
            } else if (lowerArgs.equals("java")) {
                text = sectionJava();
            } else if (lowerArgs.equals("ollama")) {
                text = sectionOllama();
            } else if (lowerArgs.equals("mem")) {
                text = sectionMem();
            } else if (lowerArgs.equals("time")) {
                text = sectionTime();
            } else {
                text = "❌ Unknown subcommand. Try:\n"
                        + "- `sys:` (all sections)\n"
                        + "- `sys: os`\n"
                        + "- `sys: java`\n"
                        + "- `sys: ollama`\n"
                        + "- `sys: mem`\n"
                        + "- `sys: time`\n";
            }

            sse.textDelta(text);
            sse.finish("end_turn");
        } catch (Exception e) {
            sse.fail("Sys command failed: " + e.getMessage());
        }
    }

    @Override
    public String getName() {
        return "sys: <section>";
    }

    @Override
    public String getDescription() {
        return "System diagnostics (read-only): `sys: os`, `sys: java`, `sys: ollama`, `sys: mem`, `sys: time`. "
                + "Run bare `sys:` for all sections.";
    }

    // ============================================================
    //  Секции
    // ============================================================

    private String sectionOs() {
        StringBuilder sb = new StringBuilder();
        sb.append("### OS\n\n");
        sb.append("- name: `").append(System.getProperty("os.name", "?")).append("`\n");
        sb.append("- version: `").append(System.getProperty("os.version", "?")).append("`\n");
        sb.append("- arch: `").append(System.getProperty("os.arch", "?")).append("`\n");
        return sb.toString();
    }

    private String sectionJava() {
        StringBuilder sb = new StringBuilder();
        sb.append("### Java\n\n");
        sb.append("- version: `").append(System.getProperty("java.version", "?")).append("`\n");
        sb.append("- vendor: `").append(System.getProperty("java.vendor", "?")).append("`\n");
        sb.append("- vm: `").append(System.getProperty("java.vm.name", "?")).append("`\n");
        sb.append("- home: `").append(System.getProperty("java.home", "?")).append("`\n");
        return sb.toString();
    }

    private String sectionOllama() {
        AppConfig cfg = AppConfig.current();
        String model = RuntimeState.getActiveModel();
        boolean emb = RuntimeState.isEmbeddingMode();

        boolean reachable;
        int modelCount = 0;
        String err = null;
        try {
            var tags = OllamaClient.tags();
            var models = tags.optJSONArray("models");
            modelCount = models == null ? 0 : models.length();
            reachable = true;
        } catch (Exception e) {
            reachable = false;
            err = e.getMessage();
        }

        StringBuilder sb = new StringBuilder();
        sb.append("### Ollama\n\n");
        sb.append("- url: `").append(cfg.ollamaUrl).append("`\n");
        sb.append("- active model: `").append(model).append("`")
                .append(emb ? " *(embedding mode)*" : "").append("\n");
        if (reachable) {
            sb.append("- reachable: ✅ yes, ").append(modelCount).append(" model(s) installed\n");
        } else {
            sb.append("- reachable: ❌ no — ").append(err == null ? "unknown error" : err).append("\n");
        }
        sb.append("- think enabled (config): `").append(cfg.think).append("`\n");
        return sb.toString();
    }

    private String sectionMem() {
        Runtime rt = Runtime.getRuntime();
        long total = rt.totalMemory();
        long free = rt.freeMemory();
        long used = total - free;
        long max = rt.maxMemory();

        StringBuilder sb = new StringBuilder();
        sb.append("### Memory (JVM heap)\n\n");
        sb.append("- used: ").append(fmtBytes(used)).append("\n");
        sb.append("- allocated: ").append(fmtBytes(total)).append("\n");
        sb.append("- max: ").append(fmtBytes(max)).append("\n");
        if (max > 0) {
            sb.append("- usage: ")
                    .append(String.format(Locale.ROOT, "%.1f%%", 100.0 * used / max))
                    .append("\n");
        }
        return sb.toString();
    }

    private String sectionTime() {
        long uptimeMs = ManagementFactory.getRuntimeMXBean().getUptime();
        Duration d = Duration.ofMillis(uptimeMs);
        long h = d.toHours();
        long m = d.minusHours(h).toMinutes();
        long s = d.minusHours(h).minusMinutes(m).getSeconds();

        StringBuilder sb = new StringBuilder();
        sb.append("### Time\n\n");
        sb.append("- now (UTC): `").append(Instant.now()).append("`\n");
        sb.append("- uptime: ").append(h).append("h ")
                .append(m).append("m ").append(s).append("s")
                .append(" (").append(uptimeMs).append(" ms)\n");
        return sb.toString();
    }

    private static String fmtBytes(long bytes) {
        if (bytes <= 0) return "0 B";
        double kb = bytes / 1024.0;
        if (kb < 1.0) return bytes + " B";
        double mb = kb / 1024.0;
        if (mb < 1.0) return String.format(Locale.ROOT, "%.1f KB", kb);
        return String.format(Locale.ROOT, "%.2f MB", mb);
    }
}