package ru.miacomsoft.api.commands;

import ru.miacomsoft.api.python.PythonSession;
import ru.miacomsoft.api.utils.AppConfig;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;

import java.io.IOException;
import java.util.Locale;

/**
 * Экспандер "python:" — выполнение Python-кода в Jupyter-подобной сессии.
 *
 * Формы:
 *   python:<code>              — выполнить код; сессия сохраняет состояние
 *   python+:<code>             — то же, но результат уходит обратно в LLM
 *
 * Управление сессией:
 *   python:stop   / python:kill             — остановить сессию
 *   python:reset  / python:new / python:restart — перезапустить
 *   python:status / python:info             — состояние
 *
 * Отличия от exec: / sh::
 *   - exec:/sh: каждый раз запускают НОВЫЙ процесс;
 *   - python: живёт в постоянной сессии, переменные, imports и функции
 *     сохраняются между вызовами (как ячейки в Jupyter Notebook).
 *
 * Доступ для LLM: allow_llm_python. В Anthropic-режиме LLM пишет
 * `[FETCH] python:<code>`; в Hermes/OpenAI-режиме — native tool
 * execute_python (см. LlmToolCall.toDirective()).
 */
public class PythonCommand implements ContextExpander {

    /** 0 — без таймаута (снять сессию можно через `python:stop`). */
    private static final long CELL_TIMEOUT_SECONDS =
            Long.getLong("python.cell.timeoutSec", 300L);

    @Override
    public boolean matches(String input) {
        String lower = input.toLowerCase(Locale.ROOT).trim();
        return lower.equals("python:")
                || lower.startsWith("python:")
                || lower.startsWith("python+:");
    }

    @Override
    public boolean allowedForLlm() {
        return AppConfig.current().allowLlmPython;
    }

    @Override
    public boolean visibleToUser() {
        // Как sql: — блок уходит в чат терминально (или в LLM для python+:).
        // Живой стриминг включается при вызове из [FETCH].
        return false;
    }

    @Override
    public boolean isTerminal(String input) {
        // python+ → отдать результат LLM; python: → только пользователю.
        return !input.trim().toLowerCase(Locale.ROOT).startsWith("python+:");
    }

    @Override
    public String expand(String input) throws IOException {
        return runAndBuild(input, null);
    }

    @Override
    public String expandAndDisplay(String input, CommandExecutor.OutputCallback sink) throws IOException {
        return runAndBuild(input, sink);
    }

    @Override
    public String getName() {
        return "python:<code> | python+:<code> | python:stop|reset|status";
    }

    @Override
    public String getDescription() {
        return "Execute Python code in a persistent Jupyter-like session. "
                + "State (variables, imports) is preserved between calls. "
                + "`python:` shows the result to the user; `python+:` sends it back to the LLM. "
                + "`python:stop` kills the session, `python:reset` restarts it, "
                + "`python:status` shows state. "
                + "LLM may call `[FETCH] python:<code>` when `allow_llm_python=true`.";
    }

    // ============================================================
    //  Основной поток
    // ============================================================

    private String runAndBuild(String input, CommandExecutor.OutputCallback sink) throws IOException {
        boolean returnToLlm = input.toLowerCase(Locale.ROOT).trim().startsWith("python+:");
        String prefix = returnToLlm ? "python+:" : "python:";
        String raw = input.substring(prefix.length()).trim();

        if (raw.isEmpty()) {
            return handleStatus(sink);
        }

        // Управляющие подкоманды: сравнение по всей строке (trim + lower).
        String lower = raw.toLowerCase(Locale.ROOT).trim();
        if (lower.equals("stop") || lower.equals("kill")) {
            return handleStop(sink);
        }
        if (lower.equals("reset") || lower.equals("new") || lower.equals("restart")) {
            return handleReset(sink);
        }
        if (lower.equals("status") || lower.equals("info") || lower.equals("list")) {
            return handleStatus(sink);
        }

        return executeCode(raw, returnToLlm, sink);
    }

    // ============================================================
    //  Выполнение ячейки
    // ============================================================

    private String executeCode(String code, boolean returnToLlm, CommandExecutor.OutputCallback sink)
            throws IOException {
        // Заголовок с кодом — только для пользователя (LLM его и так знает).
        if (sink != null) {
            sink.onOutput("```python\n" + code + "\n```\n");
        }

        StringBuilder captured = new StringBuilder();
        PythonSession.Result res;
        try {
            res = PythonSession.execute(code, text -> {
                captured.append(text);
                if (sink != null) sink.onOutput(text);
            }, CELL_TIMEOUT_SECONDS);
        } catch (IOException e) {
            String err = "❌ Python session error: " + e.getMessage();
            if (sink != null) sink.onOutput(err + "\n");
            return buildFatalBlock(code, err);
        }

        // Итоговая строка пользователю.
        if (sink != null) {
            if (res.hasResult && res.result != null) {
                sink.onOutput("\n→ " + res.result + "\n");
            }
            if (res.timedOut) {
                sink.onOutput("\n[timeout, " + res.elapsedMs + " ms]\n");
            } else if (res.cancelled) {
                sink.onOutput("\n[cancelled, " + res.elapsedMs + " ms]\n");
            } else if (!res.ok) {
                sink.onOutput("\n[error, " + res.elapsedMs + " ms]\n");
            } else {
                sink.onOutput("\n[ok, " + res.elapsedMs + " ms]\n");
            }
        }

        return buildBlock(code, captured.toString(), res, returnToLlm);
    }

    // ============================================================
    //  Построение блоков для LLM
    // ============================================================

    private String buildBlock(String code, String capturedOutput,
                              PythonSession.Result res, boolean returnToLlm) {
        StringBuilder sb = new StringBuilder();
        sb.append("=== PYTHON START ===\n");
        sb.append("session: ").append(PythonSession.describe()).append("\n");
        sb.append("elapsed_ms: ").append(res.elapsedMs).append("\n");

        if (res.timedOut) {
            sb.append("status: timeout\n");
            sb.append("note: session was killed after ")
                    .append(CELL_TIMEOUT_SECONDS).append("s. ");
            sb.append("Next python: call will start a fresh session.\n");
        } else if (res.cancelled) {
            sb.append("status: cancelled\n");
        } else if (!res.ok) {
            sb.append("status: error\n");
        } else {
            sb.append("status: ok\n");
        }

        if (capturedOutput != null && !capturedOutput.isEmpty()) {
            sb.append("--- stdout ---\n");
            sb.append(capturedOutput);
            if (!capturedOutput.endsWith("\n")) sb.append("\n");
        } else {
            sb.append("--- stdout ---\n(empty)\n");
        }

        if (res.hasResult && res.result != null) {
            sb.append("--- result ---\n").append(res.result).append("\n");
        }

        if (res.error != null && !res.error.isEmpty()) {
            sb.append("--- traceback ---\n").append(res.error);
            if (!res.error.endsWith("\n")) sb.append("\n");
        }

        sb.append("=== PYTHON END ===\n");

        // Пояснение, как LLM использовать этот блок.
        if (returnToLlm) {
            sb.append("\nNote: the code above has already executed. ");
            sb.append("The session retains all variables and imports — ");
            sb.append("use `[FETCH] python:print(<var>)` to inspect further, ");
            sb.append("or `[FETCH] python:<new code>` to continue working.\n");
        }
        return sb.toString();
    }

    private String buildFatalBlock(String code, String error) {
        StringBuilder sb = new StringBuilder();
        sb.append("=== PYTHON START ===\n");
        sb.append("status: fatal (session not started)\n");
        sb.append("code:\n").append(code).append("\n");
        sb.append("error: ").append(error).append("\n");
        sb.append("=== PYTHON END ===\n");
        return sb.toString();
    }

    // ============================================================
    //  Управляющие подкоманды
    // ============================================================

    private String handleStop(CommandExecutor.OutputCallback sink) {
        boolean wasRunning = PythonSession.isRunning();
        String before = wasRunning ? PythonSession.describe() : "<not running>";
        PythonSession.stop();

        String userMsg = wasRunning
                ? "✅ Python session stopped (" + before + ")\n"
                : "ℹ️ Python session was not running.\n";
        if (sink != null) sink.onOutput(userMsg);

        return "=== PYTHON SESSION ===\n"
                + "action: stop\n"
                + "was_running: " + wasRunning + "\n"
                + "previous: " + before + "\n"
                + "=== PYTHON END ===\n";
    }

    private String handleReset(CommandExecutor.OutputCallback sink) {
        boolean wasRunning = PythonSession.isRunning();
        PythonSession.stop();

        try {
            PythonSession.ensureStarted();
            String desc = PythonSession.describe();
            String userMsg = "✅ Python session "
                    + (wasRunning ? "reset" : "started")
                    + " (" + desc + ")\n";
            if (sink != null) sink.onOutput(userMsg);

            return "=== PYTHON SESSION ===\n"
                    + "action: reset\n"
                    + "was_running: " + wasRunning + "\n"
                    + "new_session: " + desc + "\n"
                    + "=== PYTHON END ===\n";
        } catch (IOException e) {
            String userMsg = "❌ Failed to start Python session: " + e.getMessage() + "\n";
            if (sink != null) sink.onOutput(userMsg);

            return "=== PYTHON SESSION ===\n"
                    + "action: reset\n"
                    + "status: failed\n"
                    + "error: " + e.getMessage() + "\n"
                    + "=== PYTHON END ===\n";
        }
    }

    private String handleStatus(CommandExecutor.OutputCallback sink) {
        boolean running = PythonSession.isRunning();
        String desc = running ? PythonSession.describe() : "<not running>";

        String userMsg = running
                ? "🐍 Python session: " + desc + "\n"
                : "ℹ️ Python session is not running. "
                + "Use `python: <code>` to start it, "
                + "or `python:reset` to start immediately.\n";
        if (sink != null) sink.onOutput(userMsg);

        return "=== PYTHON SESSION ===\n"
                + "action: status\n"
                + "running: " + running + "\n"
                + "description: " + desc + "\n"
                + "config: allow_llm_python=" + AppConfig.current().allowLlmPython
                + ", executable=" + (AppConfig.current().pythonExecutable.isEmpty()
                ? "<auto>" : AppConfig.current().pythonExecutable)
                + ", idle_timeout_sec=" + AppConfig.current().pythonSessionIdleTimeoutSec
                + "\n"
                + "=== PYTHON END ===\n";
    }
}