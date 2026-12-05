package ru.miacomsoft.api;

import com.sun.net.httpserver.HttpExchange;
import org.json.JSONArray;
import org.json.JSONObject;
import ru.miacomsoft.api.commands.CommandRouter;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * POST /anthropic/v1/messages
 *
 * Транслирует Anthropic Messages API → Ollama /api/chat и обратно.
 *
 * Автоматический подбор модели (Auto-Alias):
 *   Если клиент присылает имя модели, которого нет в Ollama, proxy пытается
 *   подобрать подходящую модель из установленных на основе эвристик:
 *     - "coder" / "code"             -> модель с "coder" / "code"
 *     - "flash" / "lite" / "fast"    -> самая маленькая модель
 *     - "pro" / "max" / "large"      -> самая большая модель
 *     - "r1" / "reason"              -> модель с "r1" / "reason"
 *     - "vl" / "vision" / "image"    -> модель с "vl" / "vision"
 *     - "gpt" / "oss"                -> модель с "gpt" / "oss"
 *   Если ничего не подошло — fallback на RuntimeState.getActiveModel().
 */
public final class AnthropicMessagesHandler {

    private static final long MAX_BODY_BYTES = 10L * 1024 * 1024;

    private static final int MAX_ASSISTANT_CHARS       = 4000;
    private static final int MAX_USER_CHARS            = 8000;
    private static final int MAX_USER_CHARS_WITH_FILES = 24000;
    private static final int MAX_INLINE_FILE_CHARS     = 15000;
    private static final int MAX_PROMPT_CHARS          = 6000;
    private static final int MIN_KEEP_MESSAGES         = 4;

    /** Кэш списка моделей Ollama с TTL 5 сек. */
    private static final long MODEL_CACHE_TTL_MS = 5_000L;
    private static volatile long modelCacheExpiresAt = 0L;
    private static volatile List<OllamaClient.ModelInfo> modelCache = Collections.emptyList();

    private AnthropicMessagesHandler() {}

    /** Пара "запрошено клиентом" / "реально используется в Ollama". */
    private record ResolvedModel(String requested, String resolved) {}

    public static void handle(HttpExchange ex) throws IOException {
        Http.setCors(ex);
        if (!Http.gate(ex)) return;
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            Http.writeError(ex, 405, "method not allowed");
            return;
        }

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

        // ---------- 1) ПЕРЕХВАТ КОМАНД ----------
        String lastUserText = getLastUserText(req);
        if (CommandRouter.tryExecute(ex, lastUserText)) {
            return;
        }

        // ---------- 2) РАЗРЕШЕНИЕ МОДЕЛИ ----------
        ResolvedModel model = resolveRequestedModel(req);

        // ---------- 3) ПРОВЕРКА НА РЕЖИМ ЭМБЕДДИНГОВ ----------
        if (isEmbeddingModel(model.resolved()) && lastUserText != null && !lastUserText.trim().isEmpty()) {
            handleEmbedding(ex, model, lastUserText);
            return;
        }

        // ---------- 4) ОБЫЧНЫЙ ЧАТ ----------
        boolean clientThinking = false;
        JSONObject thinkingObj = req.optJSONObject("thinking");
        if (thinkingObj != null && "enabled".equalsIgnoreCase(thinkingObj.optString("type", ""))) {
            clientThinking = true;
        }
        boolean think = AppConfig.current().think && clientThinking;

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

        String modelLabel = model.requested().equals(model.resolved())
                ? model.requested()
                : model.requested() + " → " + model.resolved();
        Log.info(LogSubsystem.MSG, "in messages=" + parsed.historyCount
                + ", omitted=" + parsed.omittedCount
                + ", out ollama messages=" + parsed.ollamaMessages.length()
                + ", inlineDocs=" + parsed.inlineDocCount
                + ", think=" + think
                + ", model=" + modelLabel);

        ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.getResponseHeaders().set("Connection", "keep-alive");
        ex.getResponseHeaders().set("X-Accel-Buffering", "no");
        ex.sendResponseHeaders(200, 0);
        OutputStream os = ex.getResponseBody();

        SseWriter sse = new SseWriter(os);

        // Запускаем фоновый поток для SSE-пингов (защита от таймаута клиента)
        AtomicBoolean firstChunkReceived = new AtomicBoolean(false);
        Thread heartbeat = new Thread(() -> {
            try {
                while (!firstChunkReceived.get() && !sse.isClosed()) {
                    Thread.sleep(2000);
                    if (!firstChunkReceived.get() && !sse.isClosed()) {
                        sse.ping();
                    }
                }
            } catch (InterruptedException ignored) {}
        });
        heartbeat.setDaemon(true);
        heartbeat.start();

        try {
            sse.startMessage(model.requested());

            JSONObject ollamaReq = new JSONObject();
            ollamaReq.put("model", model.resolved());
            ollamaReq.put("messages", parsed.ollamaMessages);
            ollamaReq.put("stream", true);
            ollamaReq.put("think", think);

            OllamaClient.chatStream(ollamaReq, new OllamaClient.StreamHandler() {
                @Override
                public void onLine(String line) {
                    try {
                        JSONObject chunk = new JSONObject(line);
                        if (chunk.has("error")) {
                            String err = chunk.optString("error", "unknown error");
                            Log.error(LogSubsystem.MSG, "Ollama error chunk: " + err);
                            sse.fail(err);
                            return;
                        }
                        boolean done = chunk.optBoolean("done", false);
                        JSONObject msg = chunk.optJSONObject("message");
                        if (msg != null) {
                            String thinkingText = msg.optString("thinking", "");
                            String content = msg.optString("content", "");

                            // Останавливаем пинги при получении первого осмысленного токена
                            if (!thinkingText.isEmpty() || !content.isEmpty()) {
                                firstChunkReceived.set(true);
                            }

                            if (!thinkingText.isEmpty()) sse.thinkingDelta(thinkingText);
                            if (!content.isEmpty()) sse.textDelta(content);
                        }
                        if (done) {
                            firstChunkReceived.set(true);
                            sse.finish(toAnthropicStopReason(chunk.optString("done_reason", "stop")));
                        }
                    } catch (Exception e) {
                        Log.error(LogSubsystem.MSG, "parse chunk failed: " + e.getMessage() + " | raw line: " + line);
                        sse.fail("parse chunk failed: " + e.getMessage());
                    }
                }

                @Override
                public void onEnd() {
                    firstChunkReceived.set(true);
                    if (!sse.isClosed()) {
                        Log.warn(LogSubsystem.MSG, "Ollama stream ended without 'done:true' chunk (model=" + model.resolved() + ")");
                        sse.finish("end_turn");
                    }
                }

                @Override
                public void onError(Throwable t) {
                    firstChunkReceived.set(true);
                    String err = t.getMessage() == null ? t.toString() : t.getMessage();
                    Log.error(LogSubsystem.MSG, "Ollama stream error (model=" + model.resolved() + "): " + err);
                    if (t.getCause() != null) {
                        Log.error(LogSubsystem.MSG, "Caused by: " + t.getCause().getMessage());
                    }
                    sse.fail(err);
                }
            }, sse::isClosed);

        } catch (Exception e) {
            firstChunkReceived.set(true);
            Log.error(LogSubsystem.MSG, "Failed to send to Ollama: " + e.getMessage());
            sse.fail("send to ollama failed: " + e.getMessage());
        }
    }

    /**
     * Определяет пару (requested, resolved).
     */
    private static ResolvedModel resolveRequestedModel(JSONObject req) {
        String requested = req.optString("model", "").trim();
        String active = RuntimeState.getActiveModel();

        if (requested.isEmpty()) {
            return new ResolvedModel(active, active);
        }

        List<OllamaClient.ModelInfo> installed = getCachedModels();

        // 1. Точное совпадение
        for (OllamaClient.ModelInfo info : installed) {
            if (info.name.equals(requested)) {
                if (!requested.equals(active)) {
                    RuntimeState.setActiveModel(requested);
                    Log.info(LogSubsystem.MSG, "model from request: " + active + " → " + requested);
                }
                return new ResolvedModel(requested, requested);
            }
        }

        // 2. Автоматический подбор
        String autoAlias = findAutoAlias(requested, installed);
        if (autoAlias != null) {
            RuntimeState.setActiveModel(autoAlias);
            Log.info(LogSubsystem.MSG, "auto-alias: " + requested + " → " + autoAlias);
            return new ResolvedModel(requested, autoAlias);
        }

        // 3. Fallback
        Log.warn(LogSubsystem.MSG, "model not installed and no auto-alias found: requested=" + requested
                + " — falling back to active=" + active);
        return new ResolvedModel(requested, active);
    }

    /**
     * Эвристический подбор модели по имени.
     */
    private static String findAutoAlias(String requested, List<OllamaClient.ModelInfo> installed) {
        if (installed.isEmpty()) return null;
        String lower = requested.toLowerCase(Locale.ROOT);

        List<OllamaClient.ModelInfo> chatModels = new ArrayList<>();
        for (OllamaClient.ModelInfo info : installed) {
            if (!info.isEmbedding) chatModels.add(info);
        }
        if (chatModels.isEmpty()) return null;

        // 1. Coder
        if (lower.contains("coder") || lower.contains("code")) {
            for (OllamaClient.ModelInfo info : chatModels) {
                String n = info.name.toLowerCase(Locale.ROOT);
                if (n.contains("coder") || n.contains("code")) return info.name;
            }
        }

        // 2. Flash / Lite / Fast -> самая маленькая
        if (lower.contains("flash") || lower.contains("lite") || lower.contains("mini") || lower.contains("fast")) {
            OllamaClient.ModelInfo smallest = null;
            for (OllamaClient.ModelInfo info : chatModels) {
                if (smallest == null || info.sizeBytes < smallest.sizeBytes) smallest = info;
            }
            if (smallest != null) return smallest.name;
        }

        // 3. Pro / Max / Large -> самая большая
        if (lower.contains("pro") || lower.contains("max") || lower.contains("large") || lower.contains("heavy")) {
            OllamaClient.ModelInfo largest = null;
            for (OllamaClient.ModelInfo info : chatModels) {
                if (largest == null || info.sizeBytes > largest.sizeBytes) largest = info;
            }
            if (largest != null) return largest.name;
        }

        // 4. R1 / Reason
        if (lower.contains("r1") || lower.contains("reason") || lower.contains("think")) {
            for (OllamaClient.ModelInfo info : chatModels) {
                String n = info.name.toLowerCase(Locale.ROOT);
                if (n.contains("r1") || n.contains("reason")) return info.name;
            }
        }

        // 5. Vision / VL
        if (lower.contains("vl") || lower.contains("vision") || lower.contains("image")) {
            for (OllamaClient.ModelInfo info : chatModels) {
                String n = info.name.toLowerCase(Locale.ROOT);
                if (n.contains("vl") || n.contains("vision") || n.contains("llava") || n.contains("moondream")) return info.name;
            }
        }

        // 6. GPT / OSS
        if (lower.contains("gpt") || lower.contains("oss")) {
            for (OllamaClient.ModelInfo info : chatModels) {
                String n = info.name.toLowerCase(Locale.ROOT);
                if (n.contains("gpt") || n.contains("oss")) return info.name;
            }
        }

        return null;
    }

    private static List<OllamaClient.ModelInfo> getCachedModels() {
        long now = System.currentTimeMillis();
        if (now >= modelCacheExpiresAt) {
            modelCache = OllamaClient.getModelsInfo();
            modelCacheExpiresAt = now + MODEL_CACHE_TTL_MS;
        }
        return modelCache;
    }

    private static boolean isEmbeddingModel(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.contains("embed") || lower.contains("bert")) return true;
        return name.equals(RuntimeState.getActiveModel()) && RuntimeState.isEmbeddingMode();
    }

    private static String toAnthropicStopReason(String ollamaReason) {
        return "length".equals(ollamaReason) ? "max_tokens" : "end_turn";
    }

    // ============================================================
    //  Режим эмбеддингов
    // ============================================================

    private static void handleEmbedding(HttpExchange ex, ResolvedModel model, String text) throws IOException {
        Log.info(LogSubsystem.EMBED, "Generating vector for text length=" + text.length()
                + " using model=" + model.resolved());

        ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.getResponseHeaders().set("Connection", "keep-alive");
        ex.getResponseHeaders().set("X-Accel-Buffering", "no");
        ex.sendResponseHeaders(200, 0);

        OutputStream os = ex.getResponseBody();
        SseWriter sse = new SseWriter(os);

        try {
            sse.startMessage(model.requested());

            try {
                JSONArray vector = OllamaClient.embed(model.resolved(), text);
                StringBuilder sb = new StringBuilder();
                sb.append("```json\n[\n");
                int len = vector.length();
                for (int i = 0; i < len; i++) {
                    sb.append("  ").append(String.format(Locale.ROOT, "%.6f", vector.getDouble(i)));
                    if (i < len - 1) sb.append(",");
                    sb.append("\n");
                }
                sb.append("]\n```");
                sse.textDelta(sb.toString());
            } catch (Exception e) {
                sse.textDelta("❌ Embedding failed: " + e.getMessage());
            }

            sse.finish("end_turn");
        } catch (Exception e) {
            sse.fail("Embedding error: " + e.getMessage());
        }
    }

    // ============================================================
    //  Вспомогательные методы
    // ============================================================

    private static String getLastUserText(JSONObject req) {
        JSONArray messages = req.optJSONArray("messages");
        if (messages == null) return null;

        for (int i = messages.length() - 1; i >= 0; i--) {
            JSONObject m = messages.optJSONObject(i);
            if (m == null) continue;

            if ("user".equals(m.optString("role", ""))) {
                Object content = m.opt("content");
                if (content instanceof String s) return s;

                if (content instanceof JSONArray parts) {
                    StringBuilder sb = new StringBuilder();
                    for (int j = 0; j < parts.length(); j++) {
                        JSONObject p = parts.optJSONObject(j);
                        if (p != null && "text".equals(p.optString("type", ""))) {
                            sb.append(p.optString("text", ""));
                        }
                    }
                    return sb.toString();
                }
                return null;
            }
        }
        return null;
    }

    private static List<String> extractUrlsFromText(String text) {
        List<String> urls = new ArrayList<>();
        if (text == null || text.isEmpty()) return urls;

        Pattern p1 = Pattern.compile("!\\[.*?\\]\\((https?://[^\\)]+)\\)");
        Matcher m1 = p1.matcher(text);
        while (m1.find()) {
            urls.add(m1.group(1));
        }

        if (text.trim().toLowerCase().startsWith("url:")) {
            String u = text.trim().substring(4).trim();
            if (u.startsWith("http")) urls.add(u);
        }

        return urls;
    }

    private static final class ParsedInput {
        JSONArray ollamaMessages = new JSONArray();
        int historyCount = 0;
        int omittedCount = 0;
        int inlineDocCount = 0;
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

                if (isLastUser) {
                    List<String> docs = collectDocumentsText(m);
                    for (String doc : docs) {
                        if (text.length() > 0) text += "\n\n";
                        text += doc;
                    }
                }

                if (text.length() > (isLastUser ? MAX_USER_CHARS_WITH_FILES : MAX_USER_CHARS)) {
                    text = text.substring(0, (isLastUser ? MAX_USER_CHARS_WITH_FILES : MAX_USER_CHARS)) + "… [truncated]";
                }

                JSONObject um = new JSONObject();
                um.put("role", "user");
                um.put("content", text);

                JSONArray images = collectImages(m);

                List<String> urls = extractUrlsFromText(text);
                for (String u : urls) {
                    UrlFetcher.Result res = UrlFetcher.fetch(u);
                    if (res.base64Image != null) {
                        images.put(res.base64Image);
                    }
                }

                if (images.length() > 0) um.put("images", images);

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
                if (p != null && "text".equals(p.optString("type", ""))) {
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
                if (p != null && "text".equals(p.optString("type", ""))) {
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

    private static List<String> extractFileNames(JSONObject userMsg, boolean strict) throws InvalidRequest {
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
            if (!"image".equals(p.optString("type", ""))) continue;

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

    private static List<String> collectDocumentsText(JSONObject userMsg) throws InvalidRequest {
        List<String> out = new ArrayList<>();
        Object content = userMsg.opt("content");
        if (!(content instanceof JSONArray parts)) return out;

        Set<String> inlineExt = AppConfig.current().inlineExtensions;
        boolean allowAll = inlineExt != null && inlineExt.contains("*");

        for (int i = 0; i < parts.length(); i++) {
            JSONObject p = parts.optJSONObject(i);
            if (p == null) continue;
            if (!"document".equals(p.optString("type", ""))) continue;

            JSONObject src = p.optJSONObject("source");
            if (src == null || !"file".equals(src.optString("type", ""))) continue;
            String fileId = src.optString("file_id", "");
            if (fileId.isEmpty()) continue;

            FileRegistry.FileData f = FileRegistry.get(fileId);
            if (f == null) throw new InvalidRequest("invalid file_id: " + fileId);

            if (!allowAll && !isInlineExt(f.name, inlineExt)) {
                out.add("[attached file: " + f.name + " — binary/unsupported, contents not transmitted]");
                continue;
            }

            try {
                byte[] bytes = Base64.getDecoder().decode(f.dataBase64);
                String text = new String(bytes, StandardCharsets.UTF_8);
                if (text.length() > MAX_INLINE_FILE_CHARS) {
                    text = text.substring(0, MAX_INLINE_FILE_CHARS) + "\n… [file truncated]";
                }
                out.add("[file: " + f.name + "]\n" + text + "\n[/file: " + f.name + "]");
            } catch (Exception e) {
                out.add("[file: " + f.name + " — decode failed: " + e.getMessage() + "]");
            }
        }
        return out;
    }

    private static boolean isInlineExt(String name, Set<String> inlineExt) {
        if (name == null || inlineExt == null || inlineExt.isEmpty()) return false;
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) return false;
        return inlineExt.contains(name.substring(dot + 1).toLowerCase(Locale.ROOT));
    }
}