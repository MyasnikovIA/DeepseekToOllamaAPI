package ru.miacomsoft.api.anthropic;

import com.sun.net.httpserver.HttpExchange;
import org.json.JSONObject;
import ru.miacomsoft.api.utils.AppConfig;
import ru.miacomsoft.api.core.FileRegistry;
import ru.miacomsoft.api.utils.Http;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

/**
 * POST   /anthropic/v1/files          — загрузка файла (multipart/form-data)
 * DELETE /anthropic/v1/files/{id}     — удаление из in-memory реестра
 *
 * Ключ проверяется через Http.gate() (см. Auth).
 * Лимит размера одного файла — -Dfile.maxBytes (по умолчанию 20 МиБ).
 * Лимит суммарной памяти — config.json → "max_file_storage_mb".
 */
public final class AnthropicFilesHandler {

    private static final String BASE_PATH = "/anthropic/v1/files";

    private static final long MAX_FILE_BYTES = Long.getLong("file.maxBytes", 20L * 1024 * 1024);

    private AnthropicFilesHandler() {}

    public static void handle(HttpExchange ex) throws IOException {
        Http.setCors(ex);
        if (!Http.gate(ex)) {
            return;
        }

        String method = ex.getRequestMethod().toUpperCase();
        String path = ex.getRequestURI().getPath();

        // ---------- DELETE /anthropic/v1/files/{id} ----------
        if ("DELETE".equals(method)) {
            String fileId = extractFileId(path);
            if (fileId == null || fileId.isEmpty()) {
                Http.writeError(ex, 400, "invalid file path: " + path);
                return;
            }
            FileRegistry.FileData removed = FileRegistry.remove(fileId);
            if (removed == null) {
                Http.writeError(ex, 404, "file not found: " + fileId);
                return;
            }
            JSONObject resp = new JSONObject();
            resp.put("id", fileId);
            resp.put("type", "file_deleted");
            Http.writeJson(ex, 200, resp);
            return;
        }

        // ---------- POST /anthropic/v1/files ----------
        if (!"POST".equals(method)) {
            Http.writeError(ex, 405, "method not allowed");
            return;
        }

        String contentType = ex.getRequestHeaders().getFirst("Content-Type");
        if (contentType == null || !contentType.toLowerCase().startsWith("multipart/form-data")) {
            Http.writeError(ex, 400, "expected multipart/form-data");
            return;
        }
        String boundary = extractBoundary(contentType);
        if (boundary == null || boundary.isEmpty()) {
            Http.writeError(ex, 400, "missing multipart boundary");
            return;
        }

        byte[] body;
        try (InputStream is = ex.getRequestBody()) {
            body = readAllBytesWithLimit(is, MAX_FILE_BYTES + 64 * 1024);
        } catch (SizeLimitExceeded e) {
            Http.writeError(ex, 413, "file too large (max " + MAX_FILE_BYTES + " bytes)");
            return;
        } catch (IOException e) {
            Http.writeError(ex, 500, "read body failed: " + e.getMessage());
            return;
        }

        Map<String, MultipartPart> parts;
        try {
            parts = parseMultipart(body, boundary);
        } catch (Exception e) {
            Http.writeError(ex, 400, "invalid multipart: " + e.getMessage());
            return;
        }

        MultipartPart filePart = parts.get("file");
        if (filePart == null || filePart.data.length == 0) {
            Http.writeError(ex, 400, "missing 'file' part");
            return;
        }
        if (filePart.data.length > MAX_FILE_BYTES) {
            Http.writeError(ex, 413, "file too large (max " + MAX_FILE_BYTES + " bytes)");
            return;
        }

        String filename = filePart.filename;
        if (filename == null || filename.isBlank()) filename = "file.bin";

        String mimeType = filePart.contentType;
        if (mimeType == null || mimeType.isBlank()) {
            mimeType = guessMimeByName(filename);
        }

        String fileId = FileRegistry.generateId();
        String dataBase64 = Base64.getEncoder().encodeToString(filePart.data);

        long memSize = filePart.data.length + (long) dataBase64.length() * 2;

        FileRegistry.FileData fileData = new FileRegistry.FileData(filename, mimeType, dataBase64, memSize);

        if (!FileRegistry.put(fileId, fileData)) {
            long totalMb = FileRegistry.getTotalBytes() / 1024 / 1024;
            long limitMb = AppConfig.current().maxFileStorageBytes / 1024 / 1024;
            Log.warn(LogSubsystem.FILES, "REJECTED: memory limit exceeded ("
                    + totalMb + " MB / " + limitMb + " MB)");

            Http.writeError(ex, 507, "insufficient storage: memory limit exceeded ("
                    + totalMb + " MB / " + limitMb + " MB used). "
                    + "Delete old files or increase max_file_storage_mb in config.json.");
            return;
        }

        Log.info(LogSubsystem.FILES, "uploaded id=" + fileId
                + " name=" + filename
                + " mime=" + mimeType
                + " size=" + filePart.data.length + "B"
                + " mem=" + (memSize / 1024) + "KB"
                + " (total: " + (FileRegistry.getTotalBytes() / 1024 / 1024) + " MB / "
                + (AppConfig.current().maxFileStorageBytes / 1024 / 1024) + " MB)");

        JSONObject resp = new JSONObject();
        resp.put("id", fileId);
        resp.put("type", "file");
        resp.put("size_bytes", filePart.data.length);
        resp.put("created_at", Instant.now().toString());
        resp.put("filename", filename);
        resp.put("mime_type", mimeType);

        Http.writeJson(ex, 200, resp);
    }

    // ============================================================
    //  multipart parsing (без изменений)
    // ============================================================

    private static final class MultipartPart {
        String name;
        String filename;
        String contentType;
        byte[] data;
    }

    private static String extractBoundary(String contentType) {
        for (String token : contentType.split(";")) {
            String t = token.trim();
            if (t.toLowerCase().startsWith("boundary=")) {
                String b = t.substring("boundary=".length()).trim();
                if (b.length() >= 2 && b.startsWith("\"") && b.endsWith("\"")) {
                    b = b.substring(1, b.length() - 1);
                }
                return b;
            }
        }
        return null;
    }

    private static Map<String, MultipartPart> parseMultipart(byte[] body, String boundary) {
        byte[] delimiter = ("--" + boundary).getBytes(StandardCharsets.US_ASCII);
        byte[] crlf = new byte[]{'\r', '\n'};

        Map<String, MultipartPart> result = new HashMap<>();
        int pos = 0;

        int first = indexOf(body, delimiter, pos);
        if (first < 0) throw new IllegalArgumentException("boundary not found");
        pos = first + delimiter.length;

        while (pos < body.length) {
            if (pos + 2 <= body.length && body[pos] == '-' && body[pos + 1] == '-') {
                break;
            }
            if (pos + 2 <= body.length && body[pos] == '\r' && body[pos + 1] == '\n') {
                pos += 2;
            }

            int headerEnd = indexOf(body, new byte[]{'\r', '\n', '\r', '\n'}, pos);
            if (headerEnd < 0) throw new IllegalArgumentException("part headers not terminated");
            String headersText = new String(body, pos, headerEnd - pos, StandardCharsets.UTF_8);
            int bodyStart = headerEnd + 4;

            byte[] nextDelim = new byte[crlf.length + delimiter.length];
            System.arraycopy(crlf, 0, nextDelim, 0, crlf.length);
            System.arraycopy(delimiter, 0, nextDelim, crlf.length, delimiter.length);

            int nextIdx = indexOf(body, nextDelim, bodyStart);
            if (nextIdx < 0) throw new IllegalArgumentException("next boundary not found");

            int bodyEnd = nextIdx;
            byte[] data = new byte[bodyEnd - bodyStart];
            System.arraycopy(body, bodyStart, data, 0, data.length);

            MultipartPart part = parseHeaders(headersText);
            part.data = data;
            if (part.name != null) {
                result.put(part.name, part);
            }

            pos = nextIdx + nextDelim.length;
        }

        return result;
    }

    private static MultipartPart parseHeaders(String headersText) {
        MultipartPart part = new MultipartPart();
        for (String line : headersText.split("\r\n")) {
            int colon = line.indexOf(':');
            if (colon < 0) continue;
            String headerName = line.substring(0, colon).trim().toLowerCase();
            String headerValue = line.substring(colon + 1).trim();

            if ("content-disposition".equals(headerName)) {
                part.name = extractParam(headerValue, "name");
                part.filename = extractParam(headerValue, "filename");
            } else if ("content-type".equals(headerName)) {
                part.contentType = headerValue;
            }
        }
        return part;
    }

    private static String extractParam(String header, String key) {
        String needle = key + "=\"";
        int idx = header.indexOf(needle);
        if (idx < 0) return null;
        int start = idx + needle.length();
        int end = header.indexOf('"', start);
        if (end < 0) return null;
        return header.substring(start, end);
    }

    private static int indexOf(byte[] haystack, byte[] needle, int from) {
        if (needle.length == 0) return from;
        outer:
        for (int i = from; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    // ============================================================
    //  helpers (без изменений)
    // ============================================================

    private static String extractFileId(String path) {
        if (path == null || !path.startsWith(BASE_PATH + "/")) return null;
        String tail = path.substring((BASE_PATH + "/").length());
        int slash = tail.indexOf('/');
        if (slash >= 0) tail = tail.substring(0, slash);
        try {
            return java.net.URLDecoder.decode(tail, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return tail;
        }
    }

    private static final class SizeLimitExceeded extends IOException {
        SizeLimitExceeded() { super("size limit exceeded"); }
    }

    private static byte[] readAllBytesWithLimit(InputStream is, long limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        long total = 0;
        int n;
        while ((n = is.read(buf)) > 0) {
            total += n;
            if (total > limit) throw new SizeLimitExceeded();
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static String guessMimeByName(String name) {
        String n = name == null ? "" : name.toLowerCase();
        if (n.endsWith(".png"))  return "image/png";
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg";
        if (n.endsWith(".gif"))  return "image/gif";
        if (n.endsWith(".webp")) return "image/webp";
        if (n.endsWith(".bmp"))  return "image/bmp";
        if (n.endsWith(".svg"))  return "image/svg+xml";
        if (n.endsWith(".pdf"))  return "application/pdf";
        if (n.endsWith(".txt"))  return "text/plain";
        if (n.endsWith(".md"))   return "text/markdown";
        if (n.endsWith(".json")) return "application/json";
        if (n.endsWith(".csv"))  return "text/csv";
        if (n.endsWith(".html") || n.endsWith(".htm")) return "text/html";
        if (n.endsWith(".xml"))  return "application/xml";
        if (n.endsWith(".frm"))  return "application/xml";
        if (n.endsWith(".dfrm"))  return "application/xml";
        if (n.endsWith(".doc"))  return "application/msword";
        if (n.endsWith(".docx")) return "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
        if (n.endsWith(".xls"))  return "application/vnd.ms-excel";
        if (n.endsWith(".xlsx")) return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
        if (n.endsWith(".ppt"))  return "application/vnd.ms-powerpoint";
        if (n.endsWith(".pptx")) return "application/vnd.openxmlformats-officedocument.presentationml.presentation";
        if (n.endsWith(".zip"))  return "application/zip";
        return "application/octet-stream";
    }
}