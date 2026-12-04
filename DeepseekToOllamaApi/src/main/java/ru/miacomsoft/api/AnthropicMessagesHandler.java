package ru.miacomsoft.api;

import com.sun.net.httpserver.HttpExchange;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * POST /anthropic/v1/messages
 *
 * Транслирует Anthropic Messages API → Ollama /api/chat и обратно.
 * Ключ проверяется через Http.gate() (см. Auth). Модель берётся из
 * AppConfig.current().model.
 *
 * Входящий запрос (Anthropic):
 *   {
 *     "model": "...",                       // игнорируется
 *     "system": "...",                      // → messages[0] role=system
 *     "messages": [ ... ],
 *     "stream": true
 *   }
 *
 * Исходящий запрос (Ollama /api/chat):
 *   {
 *     "model": "<AppConfig.model>",
 *     "messages": [ ... ],
 *     "stream": true
 *   }
 *
 * Ответ — SSE Anthropic:
 *   message_start → content_block_start → N×content_block_delta
 *   → content_block_stop → message_delta → message_stop
 *
 * Ошибки (сеть, HTTP 4xx/5xx Ollama, parse) → SSE-фрейм {"error":{"message":"..."}}.
 *
 * СКОЛЬЗЯЩЕЕ ОКНО:
 *   История обрезается по бюджету MAX_PROMPT_CHARS (~6000 символов).
 *   Всегда оставляем минимум MIN_KEEP_MESSAGES (4) последних сообщений.
 *   Отброшенное начало заменяется строкой в system prompt.
 *
 * ФАЙЛЫ:
 *   Прикладываются только из ТЕКУЩЕГО (последнего) user-сообщения,
 *   в поле images[] Ollama (base64). Исторические файлы упоминаются
 *   текстом "[attached file: name]".
 */
public final class AnthropicMessagesHandler {

    private static final long MAX_BODY_BYTES = 10L * 1024 * 1024;

    private static final int MAX_ASSISTANT_CHARS = 4000;
    private static final int MAX_USER_CHARS      = 8000;
    private static final int MAX_PROMPT_CHARS    = 6000;
    private static final int MIN_KEEP_MESSAGES   = 4;

    private AnthropicMessagesHandler() {}

    public static void handle(HttpExchange ex) throws IOException {
        Http.setCors(ex);
        if (!Http.gate(ex)) {
            return;
        }
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            Http.writeError(ex, 405, "method not allowed");
            return;
        }

        // ---------- 1) прочитать тело ----------
        String body;
        try (var is = ex.getRequestBody()) {
            body = Http.readBody(is, MAX_BODY_BYTES);
        } catch (IOException e) {
            Http.writeError(ex, 413, "request body too large or read failed: " + e.getMessage());
            return;
        }

        JSONObject req;
        try {
            req = new JSONObject(body);
        } catch (Exception e) {
            Http.writeError(ex, 400, "invalid json: " + e.getMessage());
            return;
        }

        // ---------- 2) распарсить ----------
        ParsedInput parsed;
        try {
            parsed = parseInput(req);
        } catch (InvalidRequest ir) {
            Http.writeError(ex, 400, ir.getMessage());
            return;
        }

        if (parsed.ollamaMessages.isEmpty()) {
            Http.writeError(ex, 400, "no user content (text or files)");
            return;
        }

        String modelName = AppConfig.current().model;

        System.out.println("[MSG] in messages=" + parsed.historyCount
                + ", omitted=" + parsed.omittedCount
                + ", out ollama messages=" + parsed.ollamaMessages.length()
                + ", model=" + modelName);

        // ---------- 3) открыть SSE ----------
        ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.getResponseHeaders().set("Connection", "keep-alive");
        ex.getResponseHeaders().set("X-Accel-Buffering", "no");
        ex.sendResponseHeaders(200, 0);
        OutputStream os = ex.getResponseBody();

        SseWriter sse = new SseWriter(os);

        String messageId = "msg-" + UUID.randomUUID().toString().replace("-", "").substring(0, 24);

        try {
            // message_start
            JSONObject startMsg = new JSONObject();
            startMsg.put("id", messageId);
            startMsg.put("model", modelName);
            startMsg.put("usage", zeroUsage());
            sse.event(new JSONObject()
                    .put("type", "message_start")
                    .put("message", startMsg));

            // content_block_start (text)
            sse.event(new JSONObject()
                    .put("type", "content_block_start")
                    .put("index", 0)
                    .put("content_block", new JSONObject()
                            .put("type", "text")
                            .put("text", "")));

            // ---------- 4) отправить в Ollama и стримить обратно ----------
            JSONObject ollamaReq = new JSONObject();
            ollamaReq.put("model", modelName);
            ollamaReq.put("messages", parsed.ollamaMessages);
            ollamaReq.put("stream", true);

            OllamaClient.chatStream(ollamaReq, new OllamaClient.StreamHandler() {
                @Override
                public void onLine(String line) {
                    try {
                        JSONObject chunk = new JSONObject(line);

                        if (chunk.has("error")) {
                            String msg = chunk.optString("error", "unknown error");
                            fail(sse, msg);
                            return;
                        }

                        boolean done = chunk.optBoolean("done", false);
                        JSONObject msg = chunk.optJSONObject("message");
                        if (msg != null) {
                            String content = msg.optString("content", "");
                            if (!content.isEmpty()) {
                                sse.delta(0, content);
                            }
                        }

                        if (done) {
                            finish(sse, chunk.optString("done_reason", "stop"));
                        }
                    } catch (Exception e) {
                        fail(sse, "parse chunk failed: " + e.getMessage());
                    }
                }

                @Override
                public void onEnd() {
                    finish(sse, "stop");
                }

                @Override
                public void onError(Throwable t) {
                    fail(sse, t.getMessage() == null ? t.toString() : t.getMessage());
                }
            });
        } catch (Exception e) {
            fail(sse, "send to ollama failed: " + e.getMessage());
        }
    }

    // ============================================================
    //  SSE финализация
    // ============================================================

    private static void finish(SseWriter sse, String ollamaDoneReason) {
        if (sse.closed) return;
        String stopReason = "length".equals(ollamaDoneReason) ? "max_tokens" : "end_turn";
        try {
            sse.event(new JSONObject()
                    .put("type", "content_block_stop")
                    .put("index", 0));
            sse.event(new JSONObject()
                    .put("type", "message_delta")
                    .put("delta", new JSONObject()
                            .put("stop_reason", stopReason)
                            .put("stop_sequence", JSONObject.NULL))
                    .put("usage", zeroUsage()));
            sse.event(new JSONObject().put("type", "message_stop"));
        } finally {
            sse.close();
        }
    }

    private static void fail(SseWriter sse, String msg) {
        if (sse.closed) return;
        try {
            JSONObject err = new JSONObject();
            err.put("message", msg == null ? "stream error" : msg);
            JSONObject payload = new JSONObject();
            payload.put("error", err);
            sse.event(payload);
        } finally {
            sse.close();
        }
    }

    // ============================================================
    //  Разбор Anthropic → Ollama (без изменений по существу)
    // ============================================================

    private static final class ParsedInput {
        JSONArray ollamaMessages = new JSONArray();
        int historyCount = 0;
        int omittedCount = 0;
    }

    private static final class InvalidRequest extends Exception {
        InvalidRequest(String msg) { super(msg); }
    }

    private static ParsedInput parseInput(JSONObject req) throws InvalidRequest {
        ParsedInput out = new ParsedInput();

        JSONArray messages = req.optJSONArray("messages");
        if (messages == null) throw new InvalidRequest("missing 'messages'");

        String systemText = req.optString("system", "").trim();
        String latestReminder = req.optString("latest_reminder", "").trim();

        List<JSONObject> history = new ArrayList<>();
        for (int i = 0; i < messages.length(); i++) {
            JSONObject m = messages.optJSONObject(i);
            if (m == null) continue;
            String role = m.optString("role", "");
            if ("latest_reminder".equals(role)) {
                String c = m.optString("content", "");
                if (!c.isEmpty()) latestReminder = c;
                continue;
            }
            if (!"user".equals(role) && !"assistant".equals(role)) continue;
            history.add(m);
        }
        if (history.isEmpty()) throw new InvalidRequest("no user message in 'messages'");

        out.historyCount = history.size();

        int lastUserIdx = -1;
        for (int i = history.size() - 1; i >= 0; i--) {
            if ("user".equals(history.get(i).optString("role", ""))) {
                lastUserIdx = i;
                break;
            }
        }
        if (lastUserIdx < 0) throw new InvalidRequest("no user message in 'messages'");

        int startIdx = computeWindowStart(history);
        out.omittedCount = startIdx;

        StringBuilder systemFull = new StringBuilder();
        if (!systemText.isEmpty()) systemFull.append(systemText);
        if (startIdx > 0) {
            if (systemFull.length() > 0) systemFull.append("\n\n");
            systemFull.append("[earlier history omitted, ")
                    .append(startIdx)
                    .append(" message")
                    .append(startIdx == 1 ? "" : "s")
                    .append("]");
        }
        if (!latestReminder.isEmpty()) {
            if (systemFull.length() > 0) systemFull.append("\n\n");
            systemFull.append("[context: ").append(latestReminder).append("]");
        }
        if (systemFull.length() > 0) {
            out.ollamaMessages.put(new JSONObject()
                    .put("role", "system")
                    .put("content", systemFull.toString()));
        }

        for (int i = startIdx; i < history.size(); i++) {
            JSONObject m = history.get(i);
            String role = m.optString("role", "");
            boolean isLastUser = (i == lastUserIdx);

            if ("user".equals(role)) {
                String text = extractUserText(m);
                if (text.isEmpty() && !isLastUser) {
                    text = "[no text]";
                }

                List<String> fileNames = extractFileNames(m, isLastUser);
                if (!fileNames.isEmpty() && !isLastUser) {
                    StringBuilder filesLine = new StringBuilder();
                    for (String fn : fileNames) {
                        if (filesLine.length() > 0) filesLine.append(", ");
                        filesLine.append(fn);
                    }
                    text = text.isEmpty()
                            ? "[attached file: " + filesLine + "]"
                            : text + "\n[attached file: " + filesLine + "]";
                }

                if (text.length() > MAX_USER_CHARS) {
                    text = text.substring(0, MAX_USER_CHARS) + "… [truncated]";
                }

                JSONObject um = new JSONObject();
                um.put("role", "user");
                um.put("content", text);

                if (isLastUser) {
                    JSONArray images = collectImages(m);
                    if (images.length() > 0) um.put("images", images);
                }

                out.ollamaMessages.put(um);

            } else { // assistant
                String text = extractAssistantText(m);
                if (text.isEmpty()) text = "[no text]";
                if (text.length() > MAX_ASSISTANT_CHARS) {
                    text = text.substring(0, MAX_ASSISTANT_CHARS) + "… [truncated]";
                }
                out.ollamaMessages.put(new JSONObject()
                        .put("role", "assistant")
                        .put("content", text));
            }
        }

        return out;
    }

    private static int computeWindowStart(List<JSONObject> history) {
        if (history.isEmpty()) return 0;

        int budget = MAX_PROMPT_CHARS;
        int startIdx = history.size();
        int kept = 0;

        for (int i = history.size() - 1; i >= 0; i--) {
            int cost = costOf(history.get(i));
            if (kept >= MIN_KEEP_MESSAGES && budget - cost < 0) break;
            budget -= cost;
            startIdx = i;
            kept++;
        }
        return startIdx;
    }

    private static int costOf(JSONObject m) {
        String role = m.optString("role", "");
        String text = "user".equals(role) ? extractUserText(m) : extractAssistantText(m);
        int limit = "user".equals(role) ? MAX_USER_CHARS : MAX_ASSISTANT_CHARS;
        if (text.length() > limit) text = text.substring(0, limit);
        return text.length() + 10;
    }

    private static String extractUserText(JSONObject userMsg) {
        Object content = userMsg.opt("content");
        if (content instanceof String s) return s;

        if (content instanceof JSONArray parts) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < parts.length(); i++) {
                JSONObject p = parts.optJSONObject(i);
                if (p == null) continue;
                if ("text".equals(p.optString("type", ""))) {
                    String t = p.optString("text", "");
                    if (!t.isEmpty()) {
                        if (sb.length() > 0) sb.append('\n');
                        sb.append(t);
                    }
                }
            }
            return sb.toString();
        }
        return "";
    }

    private static String extractAssistantText(JSONObject assistantMsg) {
        Object content = assistantMsg.opt("content");
        if (content instanceof String s) return s;

        if (content instanceof JSONArray parts) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < parts.length(); i++) {
                JSONObject p = parts.optJSONObject(i);
                if (p == null) continue;
                if ("text".equals(p.optString("type", ""))) {
                    String t = p.optString("text", "");
                    if (!t.isEmpty()) {
                        if (sb.length() > 0) sb.append('\n');
                        sb.append(t);
                    }
                }
            }
            return sb.toString();
        }
        return "";
    }

    private static List<String> extractFileNames(JSONObject userMsg, boolean strict)
            throws InvalidRequest {
        List<String> names = new ArrayList<>();
        Object content = userMsg.opt("content");
        if (!(content instanceof JSONArray parts)) return names;

        for (int i = 0; i < parts.length(); i++) {
            JSONObject p = parts.optJSONObject(i);
            if (p == null) continue;
            String type = p.optString("type", "");
            if (!"image".equals(type) && !"document".equals(type)) continue;

            JSONObject src = p.optJSONObject("source");
            if (src == null || !"file".equals(src.optString("type", ""))) continue;
            String fileId = src.optString("file_id", "");
            if (fileId.isEmpty()) continue;

            FileRegistry.FileData f = FileRegistry.get(fileId);
            if (f == null) {
                if (strict) throw new InvalidRequest("invalid file_id: " + fileId);
                continue;
            }
            names.add(f.name);
        }
        return names;
    }

    private static JSONArray collectImages(JSONObject userMsg) throws InvalidRequest {
        JSONArray images = new JSONArray();
        Object content = userMsg.opt("content");
        if (!(content instanceof JSONArray parts)) return images;

        for (int i = 0; i < parts.length(); i++) {
            JSONObject p = parts.optJSONObject(i);
            if (p == null) continue;
            String type = p.optString("type", "");
            if (!"image".equals(type)) continue;

            JSONObject src = p.optJSONObject("source");
            if (src == null || !"file".equals(src.optString("type", ""))) continue;
            String fileId = src.optString("file_id", "");
            if (fileId.isEmpty()) continue;

            FileRegistry.FileData f = FileRegistry.get(fileId);
            if (f == null) throw new InvalidRequest("invalid file_id: " + fileId);
            images.put(f.dataBase64);
        }
        return images;
    }

    // ============================================================
    //  SSE-писатель (без изменений)
    // ============================================================

    private static final class SseWriter {
        private final OutputStream os;
        private final Object lock = new Object();
        volatile boolean closed = false;

        SseWriter(OutputStream os) { this.os = os; }

        void event(JSONObject payload) {
            if (closed) return;
            synchronized (lock) {
                if (closed) return;
                try {
                    os.write(("data: " + payload.toString() + "\n\n")
                            .getBytes(StandardCharsets.UTF_8));
                    os.flush();
                } catch (IOException e) {
                    closed = true;
                    try { os.close(); } catch (IOException ignored) {}
                }
            }
        }

        void delta(int index, String text) {
            JSONObject d = new JSONObject();
            d.put("type", "text_delta");
            d.put("text", text);
            event(new JSONObject()
                    .put("type", "content_block_delta")
                    .put("index", index)
                    .put("delta", d));
        }

        void close() {
            if (closed) return;
            synchronized (lock) {
                closed = true;
                try { os.close(); } catch (IOException ignored) {}
            }
        }
    }

    private static JSONObject zeroUsage() {
        JSONObject u = new JSONObject();
        u.put("input_tokens", 0);
        u.put("output_tokens", 0);
        u.put("cache_creation_input_tokens", 0);
        u.put("cache_read_input_tokens", 0);
        return u;
    }
}