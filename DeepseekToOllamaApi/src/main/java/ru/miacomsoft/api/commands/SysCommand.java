package ru.miacomsoft.api.commands;

import com.sun.net.httpserver.HttpExchange;
import ru.miacomsoft.api.python.PythonSession;
import ru.miacomsoft.api.utils.AppConfig;
import ru.miacomsoft.api.utils.Http;
import ru.miacomsoft.api.core.OllamaClient;
import ru.miacomsoft.api.core.RuntimeState;
import ru.miacomsoft.api.utils.SseWriter;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;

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
                        + "\n" + sectionFetch() + "\n" + sectionPending()
                        + "\n" + sectionPython() + "\n" + sectionMem()
                        + "\n" + sectionTime();
            } else if (lowerArgs.equals("os")) {
                text = sectionOs();
            } else if (lowerArgs.equals("java")) {
                text = sectionJava();
            } else if (lowerArgs.equals("ollama")) {
                text = sectionOllama();
            } else if (lowerArgs.equals("fetch")) {
                text = sectionFetch();
            } else if (lowerArgs.equals("pending")) {
                text = sectionPending();
            } else if (lowerArgs.equals("python") || lowerArgs.equals("py")) {
                text = sectionPython();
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
                        + "- `sys: fetch`\n"
                        + "- `sys: pending`\n"
                        + "- `sys: python`\n"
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
        return "System diagnostics (read-only): `sys: os`, `sys: java`, `sys: ollama`, "
                + "`sys: fetch`, `sys: pending`, `sys: python`, `sys: mem`, `sys: time`. "
                + "Run bare `sys:` for all sections.";
    }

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

    private String sectionFetch() {
        AppConfig cfg = AppConfig.current();
        long token = RuntimeState.getFetchCancelToken();
        String lastDir = RuntimeState.getLastReadDirectory();
        String wd = RuntimeState.getWorkingDirectory();

        StringBuilder sb = new StringBuilder();
        sb.append("### LLM self-fetch\n\n");
        sb.append("- enabled (config): `").append(cfg.allowLlmFetch).append("`")
                .append(cfg.allowLlmFetch ? "" : " *(LLM will not be told about [FETCH])*").append("\n");
        sb.append("- exec: for LLM: `").append(cfg.allowLlmExec).append("`")
                .append(cfg.allowLlmExec
                        ? " *(LLM may run shell commands via [FETCH] exec:)*"
                        : " *(LLM does NOT know about exec:, and it will be rejected if attempted)*")
                .append("\n");
        sb.append("- python: for LLM: `").append(cfg.allowLlmPython).append("`")
                .append(cfg.allowLlmPython
                        ? " *(LLM may run [FETCH] python:<code>)*"
                        : " *(LLM does NOT know about python:, and it will be rejected if attempted)*")
                .append("\n");
        sb.append("- max iterations (config): `").append(cfg.maxFetchIterations).append("`\n");
        sb.append("- cancel token: `").append(token).append("`")
                .append(" *(incremented by /cancel; active orchestrator aborts on change)*\n");
        sb.append("- working directory: `").append(wd).append("`\n");
        if (lastDir != null) {
            sb.append("- last read directory: `").append(lastDir).append("`")
                    .append(" *(base for `read:@…` and `readdir:@…`)*\n");
        } else {
            sb.append("- last read directory: *(none yet)*\n");
        }
        sb.append("\nDirective format: `[FETCH] read:<path>`, ")
                .append("`[FETCH] readdir:<path>`, `[FETCH] curl:<curl-args>`")
                .append(cfg.allowLlmExec ? ", `[FETCH] exec:<cmd>`" : "")
                .append(cfg.allowLlmPython ? ", `[FETCH] python:<code>`" : "")
                .append(" — each on its own line. ")
                .append("Progress is shown in chat as `⏳ Refinement N/M` → `⏳ <cmd>` → `✅/❌`.\n");
        return sb.toString();
    }

    private String sectionPending() {
        StringBuilder sb = new StringBuilder();
        sb.append("### Pending session (sudo / interactive shell)\n\n");
        if (CommandExecutor.hasPendingSession()) {
            String info = CommandExecutor.getPendingInfo();
            sb.append("- status: ⏳ waiting for input\n");
            sb.append("- info: `").append(info == null ? "?" : info).append("`\n");
            sb.append("- next chat message (except `/cancel`, `sh:kill`, `sh:stop`, ")
                    .append("`cmd:kill`, `cmd:stop`) is sent to the process stdin\n");
        } else {
            sb.append("- status: ✅ idle (no process is waiting for stdin)\n");
        }
        return sb.toString();
    }

    /**
     * Python-сессия — единственная долгоживущая, поэтому диагностика
     * важна: видно PID, исполняемый файл, число ячеек, время простоя
     * и настройки конфига. Если сессия не запущена — показываем, как
     * её запустить.
     */
    private String sectionPython() {
        AppConfig cfg = AppConfig.current();
        boolean running = PythonSession.isRunning();

        StringBuilder sb = new StringBuilder();
        sb.append("### Python (Jupyter-like session)\n\n");
        sb.append("- allow_llm_python: `").append(cfg.allowLlmPython).append("`")
                .append(cfg.allowLlmPython
                        ? " *(LLM may use [FETCH] python: and execute_python)*"
                        : " *(LLM has no access)*")
                .append("\n");
        sb.append("- python_executable (config): ")
                .append(cfg.pythonExecutable == null || cfg.pythonExecutable.isBlank()
                        ? "`<auto>` (python3 → python, or py -3 on Windows)"
                        : "`" + cfg.pythonExecutable + "`")
                .append("\n");
        sb.append("- idle_timeout_sec: `").append(cfg.pythonSessionIdleTimeoutSec).append("`")
                .append(cfg.pythonSessionIdleTimeoutSec <= 0
                        ? " *(never killed by idle)*"
                        : "")
                .append("\n");
        sb.append("- status: ").append(running ? "✅ running" : "⏸ not started")
                .append("\n");
        if (running) {
            sb.append("- session: `").append(PythonSession.describe()).append("`\n");
            sb.append("\n**Note:** the session keeps variables and imports between cells. ")
                    .append("To free memory or get a fresh namespace, run `python:stop` / `python:reset`.\n");
        } else {
            sb.append("\n**Start it:** `python: <code>` from the chat, or `python:reset` for an empty session.\n");
        }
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