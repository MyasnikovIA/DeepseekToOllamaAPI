package ru.miacomsoft.api;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class CommandExecutor {

    public interface OutputCallback {
        void onOutput(String text);
    }

    public static final class CaptureResult {
        public final int     exitCode;
        public final String  output;
        public final boolean timedOut;
        public final boolean cancelled;

        public CaptureResult(int exitCode, String output, boolean timedOut, boolean cancelled) {
            this.exitCode = exitCode;
            this.output = output;
            this.timedOut = timedOut;
            this.cancelled = cancelled;
        }
    }

    private static volatile Process currentProcess = null;

    private static final Pattern ANSI_PATTERN = Pattern.compile(
            "\u001B(?:\\[[0-9;?]*[a-zA-Z]|\\][0-9][^\\u0007]*\\u0007)");

    private static final Pattern INPUT_PROMPT = Pattern.compile(
            "(?i)" +
                    "\\[sudo\\]\\s*password" +
                    "|\\benter\\s+password" +
                    "|\\bpassword\\s*:" +
                    "|\\bpassphrase\\b" +
                    "|\\[Y/n\\]" +
                    "|\\[y/N\\]" +
                    "|\\[yes/no\\]" +
                    "|\\bare\\s+you\\s+sure\\b"
    );

    private static final long PAUSE_PROBE_MS = 200L;
    private static final long PENDING_TTL_MS = 5L * 60L * 1000L;
    private static final int MAX_CAPTURE_CHARS = 1_000_000;

    /**
     * Кодировка консольного вывода на Windows, определённая один раз через `chcp`.
     * Для русской Windows обычно cp866 (OEM) или cp1251 (ANSI). Если пользователь
     * переключил консоль на UTF-8 (chcp 65001), будет UTF-8.
     */
    private static volatile Charset WINDOWS_CHARSET = null;

    private static final class PendingSession {
        Process process;
        Writer stdin;
        BufferedReader stdout;
        Charset charset;
        long startedAt;
        boolean shellMode;
    }

    private static volatile PendingSession pendingSession = null;

    public static boolean isWindows() {
        return System.getProperty("os.name").toLowerCase().contains("win");
    }

    /**
     * Возвращает актуальную charset консольного вывода на Windows.
     * Кэшируется после первого вызова. На non-Windows — UTF-8.
     */
    public static Charset getWindowsCharset() {
        if (!isWindows()) return StandardCharsets.UTF_8;
        Charset cs = WINDOWS_CHARSET;
        if (cs != null) return cs;
        synchronized (CommandExecutor.class) {
            if (WINDOWS_CHARSET != null) return WINDOWS_CHARSET;

            Charset detected = null;
            try {
                Process p = new ProcessBuilder("cmd.exe", "/c", "chcp")
                        .redirectErrorStream(true)
                        .start();
                byte[] raw = p.getInputStream().readAllBytes();
                p.waitFor(2, TimeUnit.SECONDS);
                // chcp пишет в OEM-кодировке, но цифры кодовой страницы — ASCII.
                // Читаем как ISO-8859-1, чтобы не терять байты.
                String text = new String(raw, StandardCharsets.ISO_8859_1);
                Matcher m = Pattern.compile("(\\d{3,5})").matcher(text);
                if (m.find()) {
                    String cp = "cp" + m.group(1);
                    try {
                        detected = Charset.forName(cp);
                        Log.info(LogSubsystem.CMD, "Windows console codepage detected: " + cp);
                    } catch (Exception e) {
                        Log.warn(LogSubsystem.CMD, "unknown Windows codepage: " + cp);
                    }
                }
            } catch (Exception e) {
                Log.warn(LogSubsystem.CMD, "chcp probe failed: " + e.getMessage());
            }

            if (detected == null) {
                // Fallback: типичные кодировки русской Windows.
                try { detected = Charset.forName("cp866"); }
                catch (Exception e) {
                    try { detected = Charset.forName("cp1251"); }
                    catch (Exception e2) { detected = StandardCharsets.UTF_8; }
                }
                Log.warn(LogSubsystem.CMD, "fallback codepage: " + detected.name());
            }

            WINDOWS_CHARSET = detected;
            return detected;
        }
    }

    public static boolean hasPendingSession() {
        PendingSession ps = pendingSession;
        if (ps == null) return false;
        if (!ps.process.isAlive()) {
            clearPending(ps);
            return false;
        }
        if (System.currentTimeMillis() - ps.startedAt > PENDING_TTL_MS) {
            ps.process.destroyForcibly();
            clearPending(ps);
            Log.warn(LogSubsystem.CMD, "Pending session timed out — process killed.");
            return false;
        }
        return true;
    }

    public static String getPendingInfo() {
        PendingSession ps = pendingSession;
        if (ps == null) return null;
        return "PID " + ps.process.pid()
                + " (shell=" + ps.shellMode
                + ", age=" + ((System.currentTimeMillis() - ps.startedAt) / 1000) + "s)";
    }

    private static void clearPending(PendingSession ps) {
        if (pendingSession == ps) pendingSession = null;
        if (ps != null && currentProcess == ps.process) currentProcess = null;
    }

    public static void killCurrent() {
        Process p = currentProcess;
        if (p != null && p.isAlive()) {
            p.destroyForcibly();
            Log.info(LogSubsystem.CMD, "Process killed by user request.");
        }
        PendingSession ps = pendingSession;
        if (ps != null) {
            if (ps.process.isAlive()) ps.process.destroyForcibly();
            pendingSession = null;
            Log.info(LogSubsystem.CMD, "Pending session killed by user request.");
        }
        currentProcess = null;
    }

    public static void resumeWithInput(String input, OutputCallback callback, BooleanSupplier isCancelled) {
        PendingSession ps = pendingSession;
        pendingSession = null;

        if (ps == null || !ps.process.isAlive()) {
            callback.onOutput("[No pending process to resume]\n");
            return;
        }

        boolean exitRequested = ps.shellMode && input.trim().equalsIgnoreCase("/exit");

        try {
            if (exitRequested) {
                ps.stdin.write("exit\n");
            } else {
                ps.stdin.write(input);
                ps.stdin.write('\n');
            }
            ps.stdin.flush();
        } catch (IOException e) {
            callback.onOutput("\n[Failed to write input: " + e.getMessage() + "]\n");
            ps.process.destroyForcibly();
            clearPending(ps);
            return;
        }

        readUntilExitOrPrompt(ps.process, ps.stdout, ps.stdin, ps.charset,
                ps.shellMode && !exitRequested, callback, isCancelled);
    }

    // ============================================================
    //  Терминальный путь (sh: / cmd:)
    // ============================================================

    public static void execute(String command, long timeoutSeconds, OutputCallback callback, BooleanSupplier isCancelled) {
        List<String> cmdList;
        Charset cs;

        if (isWindows()) {
            // Без "chcp 65001 >nul &": chcp не влияет на redirected stdout,
            // а реальная кодировка определяется через getWindowsCharset().
            cmdList = List.of("cmd.exe", "/c", command);
            cs = getWindowsCharset();
        } else {
            cmdList = List.of("/bin/sh", "-c", command);
            cs = StandardCharsets.UTF_8;
        }

        boolean shellMode = isInteractiveShell(command);

        try {
            ProcessBuilder pb = new ProcessBuilder(cmdList);
            pb.redirectErrorStream(true);

            String wd = RuntimeState.getWorkingDirectory();
            if (wd != null && !wd.isBlank()) {
                File dir = new File(wd);
                if (dir.isDirectory()) pb.directory(dir);
                else Log.warn(LogSubsystem.CMD, "Working directory is invalid: " + wd);
            }

            Process process = pb.start();
            currentProcess = process;

            Writer stdin = new OutputStreamWriter(process.getOutputStream(), cs);
            BufferedReader stdout = new BufferedReader(new InputStreamReader(process.getInputStream(), cs));

            readUntilExitOrPrompt(process, stdout, stdin, cs, shellMode, callback, isCancelled);

            if (process.isAlive()) {
                if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                    callback.onOutput("\n\n[Process terminated: timeout of " + timeoutSeconds + "s exceeded]");
                }
            }
        } catch (Exception e) {
            callback.onOutput("\n[Execution error: " + e.getMessage() + "]");
        } finally {
            PendingSession ps = pendingSession;
            if (ps == null || ps.process != currentProcess) {
                currentProcess = null;
            }
        }
    }

    private static boolean isInteractiveShell(String command) {
        if (command == null) return false;
        String lower = command.toLowerCase(Locale.ROOT).trim();
        if (lower.matches(".*\\bsudo\\s+(-i|--login|su|bash|sh|zsh|fish)\\b.*")) return true;
        if (lower.matches("^(bash|sh|zsh|fish)(\\s+-i)?\\s*$")) return true;
        return false;
    }

    private static void readUntilExitOrPrompt(Process process, BufferedReader reader, Writer stdin,
                                              Charset cs, boolean shellMode,
                                              OutputCallback callback, BooleanSupplier isCancelled) {
        try {
            char[] buf = new char[1024];
            int len;
            boolean promptSuspected = false;

            while ((len = reader.read(buf)) > 0) {
                if (isCancelled != null && isCancelled.getAsBoolean()) {
                    process.destroyForcibly();
                    return;
                }

                String chunk = new String(buf, 0, len);
                chunk = ANSI_PATTERN.matcher(chunk).replaceAll("");
                chunk = chunk.replace("\r", "");

                if (!chunk.isEmpty()) {
                    callback.onOutput(chunk);
                    promptSuspected = INPUT_PROMPT.matcher(chunk).find();
                }

                if (shellMode && process.isAlive()) {
                    try { Thread.sleep(PAUSE_PROBE_MS); } catch (InterruptedException ignored) {}
                    if (!reader.ready()) {
                        park(process, stdin, reader, cs, true, callback);
                        return;
                    }
                    continue;
                }

                if (promptSuspected && process.isAlive()) {
                    try { Thread.sleep(PAUSE_PROBE_MS); } catch (InterruptedException ignored) {}
                    if (!reader.ready()) {
                        park(process, stdin, reader, cs, false, callback);
                        return;
                    }
                    promptSuspected = false;
                }
            }
        } catch (IOException e) {
            callback.onOutput("\n[Read error: " + e.getMessage() + "]\n");
        }
    }

    private static void park(Process process, Writer stdin, BufferedReader reader, Charset cs,
                             boolean shellMode, OutputCallback callback) {
        PendingSession ps = new PendingSession();
        ps.process = process;
        ps.stdin = stdin;
        ps.stdout = reader;
        ps.charset = cs;
        ps.startedAt = System.currentTimeMillis();
        ps.shellMode = shellMode;
        pendingSession = ps;

        if (shellMode) {
            callback.onOutput("\n[shell ready — type /exit to close]\n");
        } else {
            callback.onOutput("\n[waiting for input... type /cancel to abort]\n");
        }
    }

    // ============================================================
    //  Неинтерактивный захват (exec:)
    // ============================================================

    public static CaptureResult executeCapture(String command, long timeoutSeconds) {
        return executeCapture(command, timeoutSeconds, null);
    }

    public static CaptureResult executeCapture(String command, long timeoutSeconds,
                                               OutputCallback liveSink) {
        List<String> cmdList;
        Charset cs;

        if (isWindows()) {
            cmdList = List.of("cmd.exe", "/c", command);
            cs = getWindowsCharset();
        } else {
            cmdList = List.of("/bin/sh", "-c", command);
            cs = StandardCharsets.UTF_8;
        }

        long startToken = RuntimeState.getFetchCancelToken();

        try {
            ProcessBuilder pb = new ProcessBuilder(cmdList);
            pb.redirectErrorStream(true);

            String wd = RuntimeState.getWorkingDirectory();
            if (wd != null && !wd.isBlank()) {
                File dir = new File(wd);
                if (dir.isDirectory()) pb.directory(dir);
            }

            Log.info(LogSubsystem.CMD, "executeCapture: cmd=\"" + command
                    + "\" wd=\"" + wd
                    + "\" cs=" + cs.name()
                    + "\" user.dir=\"" + System.getProperty("user.dir") + "\"");

            Process process = pb.start();

            try { process.getOutputStream().close(); } catch (IOException ignored) {}

            StringBuilder output = new StringBuilder();
            boolean truncated = false;
            boolean cancelled = false;
            int sinkChunks = 0;

            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), cs))) {
                char[] buf = new char[1024];
                int len;
                while ((len = reader.read(buf)) > 0) {
                    if (RuntimeState.getFetchCancelToken() != startToken) {
                        cancelled = true;
                        process.destroyForcibly();
                        break;
                    }

                    String chunk = new String(buf, 0, len);
                    chunk = ANSI_PATTERN.matcher(chunk).replaceAll("");
                    chunk = chunk.replace("\r", "");
                    if (chunk.isEmpty()) continue;

                    if (liveSink != null) {
                        if (Log.isDebugEnabled(LogSubsystem.CMD)) {
                            Log.debug(LogSubsystem.CMD, "sink chunk #" + (sinkChunks + 1)
                                    + ": " + chunk.length() + " chars");
                        }
                        liveSink.onOutput(chunk);
                        sinkChunks++;
                    }

                    if (output.length() + chunk.length() > MAX_CAPTURE_CHARS) {
                        int remaining = MAX_CAPTURE_CHARS - output.length();
                        if (remaining > 0) output.append(chunk, 0, remaining);
                        truncated = true;
                        process.destroyForcibly();
                        break;
                    }
                    output.append(chunk);
                }
            }

            if (cancelled) {
                String msg = "\n[CANCELLED by /cancel]";
                if (liveSink != null) liveSink.onOutput(msg);
                Log.info(LogSubsystem.CMD, "executeCapture cancelled: cmd=\"" + command
                        + "\" chunks=" + sinkChunks);
                return new CaptureResult(-1, output + msg, false, true);
            }

            boolean finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                String msg = "\n[TIMEOUT: command killed after " + timeoutSeconds + "s]";
                if (liveSink != null) liveSink.onOutput(msg);
                Log.warn(LogSubsystem.CMD, "executeCapture timeout: cmd=\"" + command
                        + "\" after " + timeoutSeconds + "s, chunks=" + sinkChunks);
                return new CaptureResult(-1, output + msg, true, false);
            }

            int exit = process.exitValue();
            String tail = "";
            if (truncated) {
                tail = "\n[OUTPUT TRUNCATED at " + MAX_CAPTURE_CHARS + " chars]";
                if (liveSink != null) liveSink.onOutput(tail);
            }
            Log.info(LogSubsystem.CMD, "executeCapture done: cmd=\"" + command
                    + "\" exit=" + exit + " chars=" + output.length()
                    + " chunks=" + sinkChunks
                    + " truncated=" + truncated);
            return new CaptureResult(exit, output + tail, false, false);

        } catch (Exception e) {
            String msg = "[Execution error: " + e.getMessage() + "]";
            if (liveSink != null) liveSink.onOutput(msg);
            Log.error(LogSubsystem.CMD, "executeCapture failed: cmd=\"" + command
                    + "\": " + e.getMessage());
            return new CaptureResult(-1, msg, false, false);
        }
    }
}