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
import java.util.regex.Pattern;

public class CommandExecutor {

    public interface OutputCallback {
        void onOutput(String text);
    }

    private static volatile Process currentProcess = null;

    private static final Pattern ANSI_PATTERN = Pattern.compile(
            "\u001B(?:\\[[0-9;?]*[a-zA-Z]|\\][0-9][^\\u0007]*\\u0007)");

    /**
     * Приглашение к вводу. Покрывает sudo / ssh / gpg / подтверждения apt и т.п.
     */
    private static final Pattern INPUT_PROMPT = Pattern.compile(
            "(?i)" +
                    "\\[sudo\\]\\s*password" +          // [sudo] password for user:
                    "|\\benter\\s+password" +          // Enter password:
                    "|\\bpassword\\s*:" +              // Password: / password for foo:
                    "|\\bpassphrase\\b" +              // Passphrase for key ...
                    "|\\[Y/n\\]" +                     // apt "Do you want to continue? [Y/n]"
                    "|\\[y/N\\]" +
                    "|\\[yes/no\\]" +
                    "|\\bare\\s+you\\s+sure\\b"        // Are you sure you want to ...?
    );

    /** Как долго процессу даётся «тишины» после prompt'а, прежде чем считаем, что он ждёт stdin. */
    private static final long PAUSE_PROBE_MS = 200L;

    /** TTL ожидающей сессии — 5 минут. */
    private static final long PENDING_TTL_MS = 5L * 60L * 1000L;

    // ============================================================
    //  Pending session
    // ============================================================

    private static final class PendingSession {
        Process process;
        Writer stdin;
        BufferedReader stdout;
        Charset charset;
        long startedAt;
        boolean shellMode;     // true для sudo su / sudo -i / bash и т.п.
    }

    private static volatile PendingSession pendingSession = null;

    public static boolean isWindows() {
        return System.getProperty("os.name").toLowerCase().contains("win");
    }

    /** Есть ли процесс, ждущий stdin. Безопасно вызывать из любого потока. */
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

    /** Информация для диагностики ("/status") — может быть null. */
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

    /** Убивает текущий процесс и (если есть) ожидающую сессию. */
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

    /**
     * Отправляет строку в stdin ожидающего процесса и продолжает читать его вывод.
     * Если процесс снова напечатает prompt — снова уйдёт в pending.
     * Если /exit в shell-mode — пишет "exit\n" и ждёт завершения.
     */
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
    //  Основной вход
    // ============================================================

    public static void execute(String command, long timeoutSeconds, OutputCallback callback, BooleanSupplier isCancelled) {
        List<String> cmdList;
        Charset cs = StandardCharsets.UTF_8;

        if (isWindows()) {
            cmdList = List.of("cmd.exe", "/c", "chcp 65001 >nul & " + command);
        } else {
            cmdList = List.of("/bin/sh", "-c", command);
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
            // Сохраняем currentProcess, если он ушёл в pending — до resume/kill/next execute.
            PendingSession ps = pendingSession;
            if (ps == null || ps.process != currentProcess) {
                currentProcess = null;
            }
        }
    }

    /**
     * true, если команда запускает интерактивную оболочку — такую как
     * sudo su / sudo -i / sudo bash / bash / sh. Для неё PendingSession
     * остаётся «живым» после пароля: все последующие сообщения
     * пользователя будут уходить в stdin shell'а.
     */
    private static boolean isInteractiveShell(String command) {
        if (command == null) return false;
        String lower = command.toLowerCase(Locale.ROOT).trim();
        // sudo su / sudo -i / sudo bash / sudo sh
        if (lower.matches(".*\\bsudo\\s+(-i|--login|su|bash|sh|zsh|fish)\\b.*")) return true;
        // чистая оболочка (без -c)
        if (lower.matches("^(bash|sh|zsh|fish)(\\s+-i)?\\s*$")) return true;
        return false;
    }

    // ============================================================
    //  Чтение stdout до выхода или до паузы-на-ввод
    // ============================================================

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

                // В shell-режиме — всегда парковаться, как только вывод «затих»,
                // даже если prompt не был распознан (например su печатает "# ").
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
}