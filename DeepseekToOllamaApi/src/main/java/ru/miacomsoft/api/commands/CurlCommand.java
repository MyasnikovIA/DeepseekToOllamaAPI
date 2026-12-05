package ru.miacomsoft.api.commands;

import ru.miacomsoft.api.CommandExecutor;
import ru.miacomsoft.api.Log;
import ru.miacomsoft.api.LogSubsystem;
import ru.miacomsoft.api.RuntimeState;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Команда "curl:<args>" — выполнить HTTP-запрос через системный curl
 * и вложить ответ (заголовки + тело) в контекст чата для LLM.
 *
 * Форма:
 *   curl:https://api.example.com/v1/items
 *   curl: -X POST -H "Authorization: Bearer KEY" \
 *         -d '{"name":"x","value":42}' \
 *         https://api.example.com/v1/items
 *   curl: -H "Accept: application/json" https://api.example.com/users/42
 *   curl:https://example.com/data.json
 *   Опиши структуру JSON         ← follow-up со второй строки
 *
 * Все стандартные флаги curl поддерживаются как есть, потому что мы
 * запускаем настоящий бинарь curl через sh -c / cmd /c. Наши собственные
 * флаги:
 *   -sS                 — тихо, но ошибки показывать
 *   -L                  — следовать редиректам
 *   --dump-header FILE  — заголовки в отдельный файл (в контекст идут
 *                          отдельной секцией, тело не «склеено» с ними)
 *
 * Блок в контексте:
 *
 *   === CURL START ===
 *   command: curl -sS -L <user args>
 *   status: 200 OK
 *   body_size: 1234 bytes
 *   note: URLs/paths referenced inside the response body may be relative ...
 *   --- response headers ---
 *   HTTP/1.1 200 OK
 *   Content-Type: application/json
 *   ...
 *   --- response body ---
 *   {"id":42,...}
 *   === CURL END ===
 *
 * Предупреждение по безопасности: аргументы команды попадают в контекст LLM.
 * Если в запросе есть секреты (Bearer-токены, пароли, -u user:pass),
 * используйте `sh:curl ...` — терминальный путь НЕ отправляется в LLM.
 */
public class CurlCommand implements ContextExpander {

    private static final long MAX_BODY_BYTES    = 1024L * 1024; // 1 MB
    private static final long MAX_HEADERS_BYTES =   64L * 1024; // 64 KB
    private static final long MAX_STDERR_BYTES  =   16L * 1024; // 16 KB
    private static final long TIMEOUT_SECONDS   = 60L;

    private static final Pattern STATUS_LINE =
            Pattern.compile("^HTTP/[0-9.]+\\s+(\\d{3})\\s*(.*)$", Pattern.MULTILINE);

    @Override
    public boolean matches(String input) {
        String lower = input.toLowerCase(Locale.ROOT);
        return lower.equals("curl")
                || lower.equals("curl:")
                || lower.startsWith("curl:");
    }

    @Override
    public String expand(String input) throws IOException {
        int colonIdx = input.indexOf(':');
        String raw = colonIdx >= 0 ? input.substring(colonIdx + 1).trim() : "";
        int nl = raw.indexOf('\n');
        if (nl >= 0) raw = raw.substring(0, nl).trim();

        if (raw.isEmpty()) {
            throw new IOException("usage: `curl:<curl-args> [URL]`. Examples:\n"
                    + "  `curl:https://api.example.com/v1/items`\n"
                    + "  `curl: -X POST -H \"Authorization: Bearer KEY\" "
                    + "-d '{\"a\":1}' https://api.example.com/v1/items`\n"
                    + "For requests with secrets that must NOT go to the LLM, use `sh:curl ...`.");
        }

        Path headersFile = Files.createTempFile("curl_hdr_", ".txt");
        Path stderrFile  = Files.createTempFile("curl_err_", ".txt");
        try {
            String curlLine = "curl -sS -L --dump-header \"" + headersFile + "\" " + raw;

            ProcessBuilder pb;
            if (CommandExecutor.isWindows()) {
                pb = new ProcessBuilder("cmd.exe", "/c", "chcp 65001 >nul & " + curlLine);
            } else {
                pb = new ProcessBuilder("/bin/sh", "-c", curlLine);
            }

            String wd = RuntimeState.getWorkingDirectory();
            if (wd != null && !wd.isBlank()) {
                File d = new File(wd);
                if (d.isDirectory()) pb.directory(d);
            }

            pb.redirectError(stderrFile.toFile());
            Process p = pb.start();

            ByteArrayOutputStream bodyBuf = new ByteArrayOutputStream();
            try (InputStream is = p.getInputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) > 0) {
                    bodyBuf.write(buf, 0, n);
                    if (bodyBuf.size() > MAX_BODY_BYTES) {
                        p.destroyForcibly();
                        throw new IOException("response body exceeds " + MAX_BODY_BYTES
                                + " bytes (use `sh:curl -o file ...` for large downloads)");
                    }
                }
            }

            boolean finished = p.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (!finished) {
                p.destroyForcibly();
                throw new IOException("curl timed out after " + TIMEOUT_SECONDS + "s");
            }

            int exit = p.exitValue();
            byte[] bodyBytes = bodyBuf.toByteArray();
            byte[] hdrBytes  = readCapped(headersFile, MAX_HEADERS_BYTES);
            byte[] errBytes  = readCapped(stderrFile,  MAX_STDERR_BYTES);

            if (exit != 0) {
                String err = new String(errBytes, StandardCharsets.UTF_8).trim();
                if (err.isEmpty()) err = "(no stderr output)";
                Log.warn(LogSubsystem.URL, "curl exit=" + exit + " args=" + raw + " err=" + err);
                throw new IOException("curl exited with code " + exit + ": " + err);
            }

            String headers = new String(hdrBytes, StandardCharsets.UTF_8);
            String body    = new String(bodyBytes, StandardCharsets.UTF_8);

            String status = "?";
            String statusText = "";
            Matcher sm = STATUS_LINE.matcher(headers);
            while (sm.find()) {
                status = sm.group(1);
                statusText = sm.group(2).trim();
            }

            Log.info(LogSubsystem.URL, "curl " + status + " " + bodyBytes.length + "B ← " + raw);

            StringBuilder sb = new StringBuilder();
            sb.append("=== CURL START ===\n");
            sb.append("command: curl -sS -L ").append(raw).append("\n");
            sb.append("status: ").append(status)
                    .append(statusText.isEmpty() ? "" : " " + statusText).append("\n");
            sb.append("body_size: ").append(bodyBytes.length).append(" bytes\n");
            sb.append("note: relative URLs/paths inside the response body resolve ")
                    .append("against the request URL above. To follow them, use `curl:` ")
                    .append("again with an absolute URL (or `sh:` for arbitrary follow-up).\n");
            sb.append("--- response headers ---\n");
            sb.append(headers);
            if (!headers.isEmpty() && !headers.endsWith("\n")) sb.append("\n");
            sb.append("--- response body ---\n");
            sb.append(body);
            if (!body.isEmpty() && !body.endsWith("\n")) sb.append("\n");
            sb.append("=== CURL END ===\n");
            return sb.toString();

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("curl interrupted: " + e.getMessage());
        } finally {
            try { Files.deleteIfExists(headersFile); } catch (IOException ignored) {}
            try { Files.deleteIfExists(stderrFile);  } catch (IOException ignored) {}
        }
    }

    private static byte[] readCapped(Path file, long cap) {
        try {
            if (!Files.exists(file)) return new byte[0];
            long size = Files.size(file);
            if (size <= cap) return Files.readAllBytes(file);
            byte[] head = new byte[(int) cap];
            try (InputStream is = Files.newInputStream(file)) {
                int off = 0;
                while (off < cap) {
                    int n = is.read(head, off, (int) (cap - off));
                    if (n < 0) break;
                    off += n;
                }
                if (off < cap) {
                    byte[] trimmed = new byte[off];
                    System.arraycopy(head, 0, trimmed, 0, off);
                    return trimmed;
                }
            }
            return head;
        } catch (IOException e) {
            return new byte[0];
        }
    }

    @Override
    public String getName() {
        return "curl:<curl-args> [URL]";
    }

    @Override
    public String getDescription() {
        return "Fetch URL content via the system `curl` and inject response headers+body into "
                + "the chat context. All standard curl flags work as-is "
                + "(`-X POST`, `-H \"Header: v\"`, `-d '{\"k\":\"v\"}'`, `-u`, `-F`, `-I`, `--compressed`, …). "
                + "Body limit 1 MB, timeout 60 s. Use `sh:curl ...` if credentials must NOT reach the LLM. "
                + "Follow-up question may go on the second line.";
    }
}