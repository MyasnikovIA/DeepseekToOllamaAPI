package ru.miacomsoft.api.tts;

import ru.miacomsoft.api.utils.AppConfig;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

public final class GovorilkaService {

    private static volatile Process currentProcess;
    private static final Charset CONSOLE_CHARSET = Charset.forName("Cp866");

    private GovorilkaService() {}

    public static class Result {
        public final int exitCode;
        public final String stdout;
        public final String stderr;

        public Result(int exitCode, String stdout, String stderr) {
            this.exitCode = exitCode;
            this.stdout = stdout;
            this.stderr = stderr;
        }
    }

    /** Принудительно останавливает текущий запущенный процесс озвучивания. */
    public static void stop() {
        Process p = currentProcess;
        if (p != null && p.isAlive()) {
            Log.info(LogSubsystem.CMD, "Govorilka STOP requested. Destroying process...");
            p.destroyForcibly();
        }
    }

    /** Озвучивает текст (без сохранения в файл). */
    public static synchronized Result say(String text, String voice, Integer speed) throws Exception {
        checkWindows();
        Path exePath = resolveExePath();

        AppConfig cfg = AppConfig.current();
        String v = (voice == null || voice.isBlank()) ? cfg.govorilkaVoice : voice;
        int s = (speed == null) ? cfg.govorilkaSpeed : speed;

        List<String> cmd = new ArrayList<>();
        cmd.add(exePath.toString());
        cmd.add("-E");
        cmd.add(v);
        cmd.add("-s" + s);
        cmd.add(text);

        return run(cmd, cfg.govorilkaTimeoutSec);
    }

    /** Озвучивает текст в WAV-файл. */
    public static synchronized Result sayToWav(String text, Path outputFile, String voice, Integer speed) throws Exception {
        checkWindows();
        Path exePath = resolveExePath();

        AppConfig cfg = AppConfig.current();
        String v = (voice == null || voice.isBlank()) ? cfg.govorilkaVoice : voice;
        int s = (speed == null) ? cfg.govorilkaSpeed : speed;

        List<String> cmd = new ArrayList<>();
        cmd.add(exePath.toString());
        cmd.add("-E");
        cmd.add(v);
        cmd.add("-s" + s);
        cmd.add("-TO");
        cmd.add(outputFile.toAbsolutePath().toString());
        cmd.add(text);

        return run(cmd, cfg.govorilkaTimeoutSec);
    }

    // ============================================================
    //  Внутренние методы
    // ============================================================

    private static void checkWindows() throws Exception {
        String os = System.getProperty("os.name", "").toLowerCase();
        if (!os.contains("win")) {
            throw new UnsupportedOperationException("Govorilka работает только в ОС Windows. Текущая ОС: " + os);
        }
    }

    private static Path resolveExePath() throws Exception {
        AppConfig cfg = AppConfig.current();
        String dir = cfg.govorilkaDir;

        Path targetDir = null;

        if (dir == null || dir.isBlank()) {
            targetDir = getJarDirectory();
        } else {
            Path p = Paths.get(dir);
            if (p.isAbsolute()) {
                targetDir = p;
            } else {
                // 1. Пытаемся найти относительно рабочей директории (корень проекта в IDEA)
                Path fromCwd = Paths.get(System.getProperty("user.dir")).resolve(dir).normalize();
                if (Files.exists(fromCwd.resolve("Govorilka_cp.exe")) || Files.exists(fromCwd.resolve("Govorilka_cp").resolve("Govorilka_cp.exe"))) {
                    targetDir = fromCwd;
                } else {
                    // 2. Пытаемся найти относительно папки с классами / jar-файлом
                    Path fromJar = getJarDirectory().resolve(dir).normalize();
                    if (Files.exists(fromJar.resolve("Govorilka_cp.exe")) || Files.exists(fromJar.resolve("Govorilka_cp").resolve("Govorilka_cp.exe"))) {
                        targetDir = fromJar;
                    } else {
                        // 3. Если нигде нет, оставляем путь от рабочей директории для вывода понятной ошибки
                        targetDir = fromCwd;
                    }
                }
            }
        }

        Path exePath = targetDir.resolve("Govorilka_cp.exe");
        if (!Files.exists(exePath)) {
            // Проверяем на уровень выше (на случай, если указали путь к корню, а exe внутри папки)
            Path altPath = targetDir.resolve("Govorilka_cp").resolve("Govorilka_cp.exe");
            if (Files.exists(altPath)) return altPath;

            throw new Exception("Файл Govorilka_cp.exe не найден. Проверенные пути:\n"
                    + "  - " + exePath.toAbsolutePath() + "\n"
                    + "  - " + altPath.toAbsolutePath());
        }
        return exePath;
    }

    private static Path getJarDirectory() {
        try {
            Path p = Paths.get(GovorilkaService.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            return Files.isDirectory(p) ? p : p.getParent();
        } catch (Exception e) {
            return Paths.get(System.getProperty("user.dir", ".")).toAbsolutePath().normalize();
        }
    }

    private static Result run(List<String> cmd, int timeoutSeconds) throws Exception {
        StringBuilder logCmd = new StringBuilder();
        for (String a : cmd) {
            logCmd.append(a.length() > 60 ? a.substring(0, 50) + "..." : a).append(" ");
        }
        Log.info(LogSubsystem.CMD, "Govorilka EXEC: " + logCmd.toString().trim());

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(false);

        long t0 = System.currentTimeMillis();
        Process proc = pb.start();
        currentProcess = proc;

        try { proc.getOutputStream().close(); } catch (Exception ignored) {}

        StringBuilder out = new StringBuilder();
        StringBuilder err = new StringBuilder();

        Thread tOut = new Thread(() -> readAll(proc.getInputStream(), out), "govorilka-stdout");
        Thread tErr = new Thread(() -> readAll(proc.getErrorStream(), err), "govorilka-stderr");
        tOut.setDaemon(true);
        tErr.setDaemon(true);
        tOut.start();
        tErr.start();

        boolean finished = proc.waitFor(timeoutSeconds, TimeUnit.SECONDS);

        if (!finished) {
            proc.destroyForcibly();
            proc.waitFor(5, TimeUnit.SECONDS);
            safeJoin(tOut); safeJoin(tErr);
            String stderrFinal = err + System.lineSeparator() + "[timeout " + timeoutSeconds + "s]";
            Log.warn(LogSubsystem.CMD, "Govorilka TIMEOUT: " + stderrFinal);
            return new Result(-1, out.toString(), stderrFinal);
        }

        safeJoin(tOut); safeJoin(tErr);
        int exit = proc.exitValue();

        if (exit != 0) {
            Log.warn(LogSubsystem.CMD, "Govorilka FAILED exitCode=" + exit + " stdout=[" + out + "] stderr=[" + err + "]");
        } else {
            Log.info(LogSubsystem.CMD, "Govorilka OK (" + (System.currentTimeMillis() - t0) + "ms)");
        }

        return new Result(exit, out.toString(), err.toString());
    }

    private static void readAll(InputStream is, StringBuilder sb) {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(is, CONSOLE_CHARSET))) {
            String line;
            while ((line = r.readLine()) != null) {
                sb.append(line).append(System.lineSeparator());
            }
        } catch (Exception ignored) { }
    }

    private static void safeJoin(Thread t) {
        try { t.join(2000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}