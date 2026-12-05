package ru.miacomsoft.api.commands;

import ru.miacomsoft.api.AppConfig;
import ru.miacomsoft.api.CommandExecutor;
import ru.miacomsoft.api.RuntimeState;

import java.io.IOException;
import java.util.Locale;

/**
 * Команда "exec:<cmd>" — выполнить shell-команду неинтерактивно, стримить
 * её вывод в чат и добавить структурированный блок в историю для LLM.
 *
 * Режим "dual":
 *   - пользователь видит живой вывод (по мере поступления);
 *   - LLM получает структурированный блок === EXEC START/END ===
 *     с командой, cwd, exit-кодом и полным выводом;
 *   - в дальнейших ответах LLM опирается на этот блок как на обычную
 *     историю чата.
 *
 * Отличия от "sh:<cmd>":
 *   - sh: — терминальная сессия; вывод только пользователю, в LLM НЕ идёт;
 *   - sh: поддерживает интерактив (sudo, ssh);
 *   - exec: stdin закрыт, интерактив невозможен.
 *
 * Форма:
 *   exec:ls -la
 *   exec:ps aux | grep java
 *   exec:ls -la
 *   Что здесь лежит?           ← follow-up со второй строки
 *
 * Политика безопасности (см. [FETCH-PROTOCOL]):
 *   exec: от LLM запрещён, если allow_llm_exec=false.
 *   exec: от пользователя разрешён всегда.
 */
public class ExecCommand implements ContextExpander {

    private static final long DEFAULT_TIMEOUT_SECONDS =
            Long.getLong("exec.timeoutSec", 30L);

    @Override
    public boolean matches(String input) {
        String lower = input.toLowerCase(Locale.ROOT);
        return lower.equals("exec")
                || lower.equals("exec:")
                || lower.startsWith("exec:");
    }

    @Override
    public boolean allowedForLlm() {
        return AppConfig.current().allowLlmExec;
    }

    @Override
    public boolean visibleToUser() {
        return true;
    }

    @Override
    public String expand(String input) throws IOException {
        return runAndBuild(input, null);
    }

    @Override
    public String expandAndDisplay(String input, CommandExecutor.OutputCallback sink) throws IOException {
        if (sink == null) return expand(input);
        return runAndBuild(input, sink);
    }

    // ============================================================
    //  Внутренняя логика
    // ============================================================

    private String runAndBuild(String input, CommandExecutor.OutputCallback sink) throws IOException {
        String command = extractCommand(input);
        if (command.isEmpty()) {
            throw new IOException("usage: `exec:<shell-command>` "
                    + "(non-interactive; use `sh:<cmd>` for interactive). "
                    + "Example: `exec:ls -la`.");
        }

        long timeout = DEFAULT_TIMEOUT_SECONDS;

        if (sink != null) {
            sink.onOutput("$ " + command + "\n");
        }

        CommandExecutor.CaptureResult res = CommandExecutor.executeCapture(command, timeout, sink);

        if (sink != null) {
            if (!res.output.endsWith("\n")) sink.onOutput("\n");
            if (res.exitCode != 0) {
                sink.onOutput("(exit: " + res.exitCode
                        + (res.timedOut ? ", TIMEOUT" : "")
                        + (res.cancelled ? ", CANCELLED" : "")
                        + ")\n");
            }
        }

        if (res.cancelled) {
            throw new IOException("exec cancelled by /cancel (command: " + command + ")");
        }

        return buildBlock(command, res);
    }

    private String extractCommand(String input) {
        int colonIdx = input.indexOf(':');
        String raw = colonIdx >= 0 ? input.substring(colonIdx + 1) : "";
        int nl = raw.indexOf('\n');
        return (nl >= 0 ? raw.substring(0, nl) : raw).trim();
    }

    private String buildBlock(String command, CommandExecutor.CaptureResult res) {
        String cwd = RuntimeState.getWorkingDirectory();

        StringBuilder sb = new StringBuilder();
        sb.append("=== EXEC START ===\n");
        sb.append("command: ").append(command).append("\n");
        sb.append("cwd: ").append(cwd == null ? "?" : cwd).append("\n");
        sb.append("exit: ").append(res.exitCode).append("\n");
        sb.append("output_size: ").append(res.output.length()).append(" bytes\n");

        StringBuilder flags = new StringBuilder();
        if (res.timedOut) flags.append("TIMEOUT");
        if (res.cancelled) {
            if (flags.length() > 0) flags.append(",");
            flags.append("CANCELLED");
        }
        if (res.output.contains("[OUTPUT TRUNCATED at")) {
            if (flags.length() > 0) flags.append(",");
            flags.append("TRUNCATED");
        }
        if (flags.length() > 0) {
            sb.append("flags: ").append(flags).append("\n");
        }

        sb.append("--- output ---\n");
        sb.append(res.output);
        if (!res.output.isEmpty() && !res.output.endsWith("\n")) sb.append("\n");
        sb.append("=== EXEC END ===\n");

        if (res.exitCode != 0) {
            sb.append("\nnote: exit=").append(res.exitCode)
                    .append(" — the command did not succeed; inspect the output above.\n");
        }
        return sb.toString();
    }

    @Override
    public String getName() {
        return "exec:<cmd>";
    }

    @Override
    public String getDescription() {
        return "Run a shell command non-interactively. Output streams to the chat in real time "
                + "and is recorded into the LLM history as an `=== EXEC START/END ===` block. "
                + "stdin is closed (`sudo`, `ssh`, `vi` will fail — use `sh:<cmd>` for interactive). "
                + "LLM may call this via `[FETCH] exec:…` only when `allow_llm_exec=true`.";
    }
}