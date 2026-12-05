package ru.miacomsoft.api.commands;

import ru.miacomsoft.api.AppConfig;
import ru.miacomsoft.api.CommandExecutor;
import ru.miacomsoft.api.RuntimeState;

import java.io.IOException;
import java.util.Locale;

/**
 * Команда "exec:<cmd>" — выполнить shell-команду неинтерактивно и добавить
 * её вывод в контекст чата для LLM.
 *
 * Отличия от "sh:<cmd>":
 *   - exec: добавляет результат в контекст LLM (как read:/curl:);
 *   - exec: НЕ поддерживает интерактив (пароль, stdin закрыт);
 *   - exec: доступна LLM через [FETCH]-директивы (если allow_llm_exec=true);
 *   - sh: остаётся терминальной командой — вывод виден только пользователю.
 *
 * Форма:
 *   exec:ls -la
 *   exec:git log --oneline -n 20
 *   exec:ps aux | grep java
 *   exec:ls -la
 *   Что здесь лежит?           ← follow-up со второй строки
 *
 * Многострочные команды — через обёртку:
 *   exec:bash -c "cd /tmp && ls && rm -f junk.txt"
 *
 * Формат блока в контексте:
 *
 *   === EXEC START ===
 *   command: ls -la
 *   cwd: /home/user/proj
 *   exit: 0
 *   output_size: 1234 bytes
 *   --- output ---
 *   total 48
 *   ...
 *   === EXEC END ===
 *
 * При проблемах добавляются флаги:
 *   flags: TIMEOUT | CANCELLED | TRUNCATED
 *
 * Политика безопасности (см. [FETCH-PROTOCOL] в SystemPrompt): exec:
 * предназначена для read-only, информационных команд. Пользователь
 * может выполнить через exec: любую команду, как и через sh:.
 */
public class ExecCommand implements ContextExpander {

    /** Дефолтный таймаут; может быть переопределён системным свойством. */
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
    public String expand(String input) throws IOException {
        int colonIdx = input.indexOf(':');
        String raw = colonIdx >= 0 ? input.substring(colonIdx + 1) : "";

        // Только первая строка — как у read:/readdir:/curl:.
        // Всё после '\n' — follow-up вопрос пользователя (обрабатывается handler'ом).
        int nl = raw.indexOf('\n');
        String command = (nl >= 0 ? raw.substring(0, nl) : raw).trim();

        if (command.isEmpty()) {
            throw new IOException("usage: `exec:<shell-command>` "
                    + "(non-interactive; use `sh:<cmd>` for interactive commands). "
                    + "Example: `exec:ls -la`.");
        }

        long timeout = DEFAULT_TIMEOUT_SECONDS;
        CommandExecutor.CaptureResult res = CommandExecutor.executeCapture(command, timeout);

        if (res.cancelled) {
            throw new IOException("exec cancelled by /cancel (command: " + command + ")");
        }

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
                    .append(" — inspect the output above; the command did not succeed.\n");
        }

        return sb.toString();
    }

    @Override
    public String getName() {
        return "exec:<cmd>";
    }

    @Override
    public String getDescription() {
        return "Run a shell command non-interactively and inject its output into the chat "
                + "context for the LLM. Same isolation as `sh:` (uses the proxy's "
                + "working directory), but stdin is closed, so interactive commands "
                + "(`sudo`, `ssh`, `vi`) fail. Use `sh:<cmd>` for interactive sessions. "
                + "The LLM may call this via `[FETCH] exec:…` only when "
                + "`allow_llm_exec=true` in config.json.";
    }
}