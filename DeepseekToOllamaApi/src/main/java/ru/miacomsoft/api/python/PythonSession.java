package ru.miacomsoft.api.python;

import org.json.JSONObject;
import ru.miacomsoft.api.commands.CommandExecutor;
import ru.miacomsoft.api.utils.AppConfig;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Jupyter-подобная Python-сессия: ОДИН subprocess на весь прокси.
 * Сохраняет состояние между вызовами (imports, переменные), работает
 * как `python -i` с постоянным namespace.
 *
 * Протокол обмена:
 *   stdin (fd 0)  → мы пишем ОДНУ JSON-строку на ячейку:
 *                   {"op":"exec","code":"..."} или {"op":"shutdown"}
 *   stderr (fd 2) → ЧИТАЕМ ОДНУ JSON-строку на ячейку (ответ):
 *                   {"ok":true,"has_result":true,"result":"42"}
 *   stdout (fd 1) → ВЕСЬ пользовательский вывод (print / sys.stdout /
 *                   sys.stderr / os.write(1|2)); стримится в sink построчно.
 *
 * Bootstrap дублирует реальный stderr → fd-дубль (_protocol_out),
 * затем делает os.dup2(1, 2) — пользовательский stderr идёт в stdout.
 * Это позволяет отличать протокол от пользовательского вывода,
 * не полагаясь на нестандартные дополнительные fd.
 *
 * Sentinel __PYCELL_END__ (пишется в stdout после протокольного ответа)
 * синхронизирует: «весь вывод ячейки уже прочитан output-pump'ом».
 */
public final class PythonSession {

    /** Sentinel-строка, которую bootstrap пишет в stdout после ответа. */
    private static final String CELL_END = "__PYCELL_END__";

    private static final Object LOCK = new Object();
    private static final AtomicInteger CELLS = new AtomicInteger();

    private static Process process;
    private static BufferedWriter stdin;
    private static BufferedReader protocolReader;   // stderr ребёнка
    private static BufferedReader outputReader;     // stdout ребёнка
    private static Thread outputPump;

    private static volatile long lastUsedAt;
    private static volatile OutputCallback currentSink;
    private static volatile CountDownLatch cellEndLatch;
    private static volatile String resolvedExecutable;

    private PythonSession() {}

    // ============================================================
    //  Публичный колбэк для стриминга пользовательского вывода
    // ============================================================

    @FunctionalInterface
    public interface OutputCallback {
        void onOutput(String text);
    }

    // ============================================================
    //  Состояние
    // ============================================================

    public static boolean isRunning() {
        Process p = process;
        return p != null && p.isAlive();
    }

    public static String describe() {
        if (!isRunning()) return "<not started>";
        return "PID " + process.pid()
                + " (exe=" + resolvedExecutable
                + ", cells=" + CELLS.get()
                + ", idle=" + ((System.currentTimeMillis() - lastUsedAt) / 1000) + "s)";
    }

    // ============================================================
    //  Lifecycle
    // ============================================================

    public static void ensureStarted() throws IOException {
        synchronized (LOCK) {
            if (isRunning()) return;
            startLocked();
        }
    }

    private static void startLocked() throws IOException {
        String exe = resolveExecutable();
        if (exe == null) {
            throw new IOException("python executable not found. "
                    + "Tried: configured `python_executable`, then python3/python"
                    + (CommandExecutor.isWindows() ? "/py -3" : "")
                    + ". Set `python_executable` in config.json.");
        }
        resolvedExecutable = exe;

        // "py -3" — два токена; остальные — один.
        String[] parts = exe.split("\\s+");
        String[] cmd = new String[parts.length + 3];
        System.arraycopy(parts, 0, cmd, 0, parts.length);
        cmd[parts.length]     = "-u";
        cmd[parts.length + 1] = "-c";
        cmd[parts.length + 2] = BOOTSTRAP;

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(false);
        pb.environment().put("PYTHONIOENCODING", "utf-8");
        pb.environment().put("PYTHONUNBUFFERED", "1");

        String ws = AppConfig.current().workspaceDir;
        if (ws != null && !ws.isEmpty()) {
            File d = new File(ws);
            if (d.isDirectory()) pb.directory(d);
        }

        process = pb.start();
        stdin          = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
        protocolReader = new BufferedReader(new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8));
        outputReader   = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));

        lastUsedAt = System.currentTimeMillis();
        CELLS.set(0);

        startOutputPumpLocked();
        scheduleIdleWatchLocked();

        Log.info(LogSubsystem.CMD, "python session started: " + exe + " (pid=" + process.pid() + ")");
    }

    private static void startOutputPumpLocked() {
        final Process p = process;
        outputPump = new Thread(() -> {
            try {
                String line;
                while ((line = outputReader.readLine()) != null) {
                    if (CELL_END.equals(line)) {
                        CountDownLatch latch = cellEndLatch;
                        if (latch != null) latch.countDown();
                        continue;
                    }
                    OutputCallback sink = currentSink;
                    if (sink != null) {
                        try { sink.onOutput(line + "\n"); } catch (Exception ignored) {}
                    }
                }
            } catch (IOException ignored) {
                // пайп закрыт — процесс завершился
            }
        }, "python-stdout-" + p.pid());
        outputPump.setDaemon(true);
        outputPump.start();
    }

    public static void stop() {
        synchronized (LOCK) {
            if (process == null) return;
            Process p = process;
            try {
                if (stdin != null) {
                    JSONObject shutdown = new JSONObject();
                    shutdown.put("op", "shutdown");
                    stdin.write(shutdown.toString());
                    stdin.write('\n');
                    stdin.flush();
                }
            } catch (IOException ignored) {}

            try {
                if (!p.waitFor(2, TimeUnit.SECONDS)) {
                    p.destroyForcibly();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                p.destroyForcibly();
            }

            try { stdin.close(); }          catch (Exception ignored) {}
            try { protocolReader.close(); } catch (Exception ignored) {}
            try { outputReader.close(); }   catch (Exception ignored) {}

            Log.info(LogSubsystem.CMD, "python session stopped (pid=" + p.pid() + ")");
            process        = null;
            stdin          = null;
            protocolReader = null;
            outputReader   = null;
            currentSink    = null;
            cellEndLatch   = null;
            CELLS.set(0);
        }
    }

    // ============================================================
    //  Execute (одна «ячейка»)
    // ============================================================

    public static final class Result {
        public final boolean ok;
        public final boolean timedOut;
        public final boolean cancelled;
        public final String  error;        // traceback или "TIMEOUT: ..."
        public final String  result;       // repr() последнего выражения
        public final boolean hasResult;
        public final long    elapsedMs;

        Result(boolean ok, boolean timedOut, boolean cancelled,
               String error, String result, boolean hasResult, long elapsedMs) {
            this.ok        = ok;
            this.timedOut  = timedOut;
            this.cancelled = cancelled;
            this.error     = error;
            this.result    = result;
            this.hasResult = hasResult;
            this.elapsedMs = elapsedMs;
        }
    }

    /**
     * Выполняет ячейку кода. Пользовательский вывод стримится в sink
     * в реальном времени. Возвращается, когда протокол сообщил о завершении
     * ячейки (ok/has_result/result) или по таймауту.
     *
     * @param timeoutSec 0 — без таймаута; иначе — принудительное убийство
     *                   сессии по истечении срока.
     */
    public static Result execute(String code, OutputCallback sink, long timeoutSec)
            throws IOException {
        synchronized (LOCK) {
            ensureStarted();
            lastUsedAt = System.currentTimeMillis();
            CELLS.incrementAndGet();

            long t0 = System.currentTimeMillis();
            currentSink   = sink;
            cellEndLatch  = new CountDownLatch(1);

            JSONObject msg = new JSONObject();
            msg.put("op", "exec");
            msg.put("code", code);

            try {
                stdin.write(msg.toString());
                stdin.write('\n');
                stdin.flush();
            } catch (IOException e) {
                stop();
                throw new IOException("python session died before write: " + e.getMessage(), e);
            }

            ScheduledFuture<?> watchdog = null;
            if (timeoutSec > 0) {
                final Process p = process;
                watchdog = SCHEDULER.schedule(() -> {
                    try {
                        Log.warn(LogSubsystem.CMD,
                                "python cell timed out after " + timeoutSec + "s — killing process");
                        p.destroyForcibly();
                    } catch (Exception ignored) {}
                }, timeoutSec, TimeUnit.SECONDS);
            }

            String protocolLine;
            try {
                protocolLine = protocolReader.readLine();
            } catch (IOException e) {
                protocolLine = null;
            } finally {
                if (watchdog != null) watchdog.cancel(false);
            }

            long elapsed = System.currentTimeMillis() - t0;

            if (protocolLine == null || !process.isAlive()) {
                boolean timedOut = protocolLine == null;
                stop();
                return new Result(false, timedOut, false,
                        timedOut ? "TIMEOUT: killed after " + timeoutSec + "s"
                                : "session died unexpectedly",
                        null, false, elapsed);
            }

            JSONObject res;
            try {
                res = new JSONObject(protocolLine);
            } catch (Exception e) {
                stop();
                return new Result(false, false, false,
                        "protocol error: " + e.getMessage() + " | raw=" + protocolLine,
                        null, false, elapsed);
            }

            // Дождаться, пока output-pump прочитает весь вывод ячейки.
            try { cellEndLatch.await(500, TimeUnit.MILLISECONDS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }

            currentSink   = null;
            cellEndLatch  = null;

            return new Result(
                    res.optBoolean("ok", false),
                    false,
                    false,
                    res.optString("err", ""),
                    res.optString("result", null),
                    res.optBoolean("has_result", false),
                    elapsed
            );
        }
    }

    // ============================================================
    //  Executable resolution
    // ============================================================

    private static String resolveExecutable() {
        String configured = AppConfig.current().pythonExecutable;
        if (configured != null && !configured.isBlank()) {
            if (tryExec(configured)) return configured.trim();
            Log.warn(LogSubsystem.CMD,
                    "configured python_executable not usable: " + configured);
        }
        boolean isWin = CommandExecutor.isWindows();
        String[] candidates = isWin
                ? new String[]{"py -3", "python", "python3"}
                : new String[]{"python3", "python"};
        for (String c : candidates) {
            if (tryExec(c)) return c;
        }
        return null;
    }

    private static boolean tryExec(String cmd) {
        try {
            String[] parts = cmd.trim().split("\\s+");
            String[] full  = new String[parts.length + 1];
            System.arraycopy(parts, 0, full, 0, parts.length);
            full[parts.length] = "--version";
            Process p = new ProcessBuilder(full).redirectErrorStream(true).start();
            boolean done = p.waitFor(3, TimeUnit.SECONDS);
            return done && p.exitValue() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    // ============================================================
    //  Idle watcher
    // ============================================================

    private static final ScheduledExecutorService SCHEDULER =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "python-session-scheduler");
                t.setDaemon(true);
                return t;
            });

    private static void scheduleIdleWatchLocked() {
        int timeout = AppConfig.current().pythonSessionIdleTimeoutSec;
        if (timeout <= 0) return;
        SCHEDULER.scheduleWithFixedDelay(() -> {
            if (!isRunning()) return;
            long idle = System.currentTimeMillis() - lastUsedAt;
            if (idle > timeout * 1000L) {
                Log.info(LogSubsystem.CMD,
                        "python session idle for " + (idle / 1000) + "s → stopping");
                stop();
            }
        }, 30, 30, TimeUnit.SECONDS);
    }

    // ============================================================
    //  Bootstrap (передаётся через -c)
    // ============================================================

    private static final String BOOTSTRAP = String.join("\n",
            "import sys, os, json, ast, traceback",
            "",
            "# Дублируем реальный stderr → отдельный fd, это наш протокольный канал.",
            "_protocol_out = os.fdopen(os.dup(2), 'w', encoding='utf-8', buffering=1)",
            "",
            "# Затем stderr → stdout, чтобы print(..., file=sys.stderr), sys.stderr.write,",
            "# os.write(2, ...) и обычный print шли в один поток fd 1 (его стримит драйвер).",
            "os.dup2(1, 2)",
            "sys.stderr = sys.stdout",
            "",
            "_ns = {'__name__': '__main__', '__builtins__': __builtins__, 'display': print}",
            "",
            "def _send(obj):",
            "    _protocol_out.write(json.dumps(obj) + '\\n')",
            "    _protocol_out.flush()",
            "",
            "for _line in sys.stdin:",
            "    _line = _line.strip()",
            "    if not _line:",
            "        continue",
            "    try:",
            "        _msg = json.loads(_line)",
            "    except Exception:",
            "        continue",
            "    _op = _msg.get('op')",
            "    if _op == 'shutdown':",
            "        break",
            "    if _op != 'exec':",
            "        _send({'ok': False, 'has_result': False,",
            "               'result': None, 'err': 'unknown op: ' + repr(_op)})",
            "        continue",
            "",
            "    _code = _msg.get('code', '')",
            "    _has_result = False",
            "    _result_repr = None",
            "    _ok = True",
            "    try:",
            "        _tree = ast.parse(_code, '<cell>', 'exec')",
            "        if _tree.body and isinstance(_tree.body[-1], ast.Expr):",
            "            _last = ast.Expression(_tree.body.pop().value)",
            "            if _tree.body:",
            "                exec(compile(_tree, '<cell>', 'exec'), _ns)",
            "            _result = eval(compile(_last, '<cell>', 'eval'), _ns)",
            "            if _result is not None:",
            "                _result_repr = repr(_result)",
            "                _has_result = True",
            "                _ns['_'] = _result",
            "        else:",
            "            exec(compile(_tree, '<cell>', 'exec'), _ns)",
            "    except SystemExit:",
            "        raise",
            "    except BaseException:",
            "        _ok = False",
            "        sys.stdout.write(traceback.format_exc())",
            "        sys.stdout.flush()",
            "",
            "    _send({'ok': _ok, 'has_result': _has_result, 'result': _result_repr})",
            "    sys.stdout.write('__PYCELL_END__\\n')",
            "    sys.stdout.flush()",
            "",
            "_send({'ok': True, 'bye': True})",
            ""
    );
}