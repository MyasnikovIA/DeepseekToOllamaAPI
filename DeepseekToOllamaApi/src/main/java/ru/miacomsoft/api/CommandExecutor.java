package ru.miacomsoft.api;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Кроссплатформенный исполнитель команд.
 * В зависимости от ОС использует "cmd.exe /c" (Windows) или "/bin/sh -c" (Linux/Mac).
 *
 * Читает stdout и stderr одновременно (они объединяются через redirectErrorStream).
 * Вывод передаётся порциями (chunk by chunk) в колбэк, чтобы UI мог стримить текст.
 */
public class CommandExecutor {

    public interface OutputCallback {
        void onOutput(String text);
    }

    /** Проверка, запущен ли сервер на Windows */
    public static boolean isWindows() {
        return System.getProperty("os.name").toLowerCase().contains("win");
    }

    /**
     * Выполняет команду, перенаправляя весь вывод (stdout+stderr) в callback.
     *
     * @param command        Команда для выполнения (без префикса sh: или cmd:)
     * @param timeoutSeconds Максимальное время работы в секундах
     * @param callback       Колбэк, принимающий куски текста
     */
    public static void execute(String command, long timeoutSeconds, OutputCallback callback) {
        List<String> cmdList;
        if (isWindows()) {
            cmdList = List.of("cmd.exe", "/c", command);
        } else {
            cmdList = List.of("/bin/sh", "-c", command);
        }

        try {
            ProcessBuilder pb = new ProcessBuilder(cmdList);
            // Объединяем stderr в stdout, чтобы клиент видел и ошибки, и обычный вывод
            pb.redirectErrorStream(true);
            Process process = pb.start();

            // В Windows cmd часто выдает текст в OEM-кодировке (например, CP866).
            // Пытаемся определить кодировку консоли, иначе используем UTF-8.
            Charset cs = StandardCharsets.UTF_8;
            if (isWindows()) {
                String enc = System.getProperty("sun.stdout.encoding");
                if (enc != null && !enc.isEmpty()) {
                    try {
                        cs = Charset.forName(enc);
                    } catch (Exception ignored) {}
                } else {
                    cs = Charset.defaultCharset();
                }
            }

            // Читаем вывод процесса
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), cs))) {
                char[] buf = new char[1024];
                int len;
                while ((len = reader.read(buf)) > 0) {
                    callback.onOutput(new String(buf, 0, len));
                }
            }

            // Ждём завершения с таймаутом
            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                callback.onOutput("\n\n[Process terminated: timeout of " + timeoutSeconds + "s exceeded]");
            }

        } catch (Exception e) {
            callback.onOutput("\n[Execution error: " + e.getMessage() + "]");
        }
    }
}