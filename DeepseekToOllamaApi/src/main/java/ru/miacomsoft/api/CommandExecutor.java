package ru.miacomsoft.api;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;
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

    public static boolean isWindows() {
        return System.getProperty("os.name").toLowerCase().contains("win");
    }

    /** Принудительно убивает текущий запущенный процесс. */
    public static void killCurrent() {
        if (currentProcess != null && currentProcess.isAlive()) {
            currentProcess.destroyForcibly();
            Log.info(LogSubsystem.CMD, "Process killed by user request.");
        }
    }

    public static void execute(String command, long timeoutSeconds, OutputCallback callback, BooleanSupplier isCancelled) {
        List<String> cmdList;
        if (isWindows()) {
            cmdList = List.of("cmd.exe", "/c", command);
        } else {
            cmdList = List.of("/bin/sh", "-c", command);
        }

        try {
            ProcessBuilder pb = new ProcessBuilder(cmdList);
            pb.redirectErrorStream(true);
            Process process = pb.start();

            currentProcess = process;

            Charset cs = StandardCharsets.UTF_8;
            if (isWindows()) {
                String enc = System.getProperty("sun.stdout.encoding");
                if (enc != null && !enc.isEmpty()) {
                    try { cs = Charset.forName(enc); } catch (Exception ignored) {}
                } else {
                    cs = Charset.defaultCharset();
                }
            }

            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), cs))) {
                char[] buf = new char[1024];
                int len;
                while ((len = reader.read(buf)) > 0) {
                    if (isCancelled.getAsBoolean()) {
                        process.destroyForcibly();
                        break;
                    }

                    String chunk = new String(buf, 0, len);
                    chunk = ANSI_PATTERN.matcher(chunk).replaceAll("");
                    chunk = chunk.replace("\r", "");

                    if (!chunk.isEmpty()) {
                        callback.onOutput(chunk);
                    }
                }
            }

            if (process.isAlive()) {
                if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                    callback.onOutput("\n\n[Process terminated: timeout of " + timeoutSeconds + "s exceeded]");
                }
            }
        } catch (Exception e) {
            callback.onOutput("\n[Execution error: " + e.getMessage() + "]");
        } finally {
            currentProcess = null;
        }
    }
}