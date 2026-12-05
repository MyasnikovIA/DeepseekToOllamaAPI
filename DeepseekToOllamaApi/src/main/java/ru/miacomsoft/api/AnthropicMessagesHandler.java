package ru.miacomsoft.api;

import com.sun.net.httpserver.HttpExchange;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * POST /anthropic/v1/messages
 *
 * Транслирует Anthropic Messages API → Ollama /api/chat и обратно.
 *
 * ПОДДЕРЖКА КОМАНД:
 *   - "help"         — список всех доступных команд.
 *   - "sh:" / "cmd:" — выполнение консольной команды.
 *   - "sh: kill"     — принудительная остановка текущей запущенной команды.
 *   - "url:"         — загрузка контента по ссылке.
 *   - "model: list"  — список установленных моделей.
 *   - "model: <имя>" — переключение активной модели.
 */
public final class AnthropicMessagesHandler {

    private static final long MAX_BODY_BYTES = 10L * 1024 * 1024;
    private static final long CMD_TIMEOUT_SECONDS = 300;

    private static final int MAX_ASSISTANT_CHARS       = 4000;
    private static final int MAX_USER_CHARS            = 8000;
    private static final int MAX_USER_CHARS_WITH_FILES = 24000;
    private static final int MAX_INLINE_FILE_CHARS     = 15000;
    private static final int MAX_PROMPT_CHARS          = 6000;
    private static final int MIN_KEEP_MESSAGES         = 4;

    private AnthropicMessagesHandler() {}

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
        if (lastUserText != null) {
            String trimmed = lastUserText.trim();
            String lower = trimmed.toLowerCase();

            if (lower.equals("help") || lower.equals("help:") || lower.startsWith("help ")) {
                handleHelpCommand(ex);
                return;
            }
            if (lower.startsWith("sh:") || lower.startsWith("cmd:")) {
                handleSystemCommand(ex, trimmed.substring(4).trim());
                return;
            }
            if (lower.startsWith("url:")) {
                handleUrlFetch(ex, trimmed.substring(4).trim());
                return;
            }
            if (lower.startsWith("model:")) {
                handleModelCommand(ex, trimmed.substring(6).trim());
                return;
            }
        }

        // ---------- 2) ПРОВЕРКА НА РЕЖИМ ЭМБЕДДИНГОВ ----------
        String modelName = RuntimeState.getActiveModel();

        if (RuntimeState.isEmbeddingMode() && lastUserText != null && !lastUserText.trim().isEmpty()) {
            handleEmbedding(ex, modelName, lastUserText);
            return;
        }

        // ---------- 3) ОБЫЧНЫЙ ЧАТ ----------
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

        System.out.println("[MSG] in messages=" + parsed.historyCount
                + ", omitted=" + parsed.omittedCount
                + ", out ollama messages=" + parsed.ollamaMessages.length()
                + ", inlineDocs=" + parsed.inlineDocCount
                + ", think=" + think
                + ", model=" + modelName);

        ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.getResponseHeaders().set("Connection", "keep-alive");
        ex.getResponseHeaders().set("X-Accel-Buffering", "no");
        ex.sendResponseHeaders(200, 0);
        OutputStream os = ex.getResponseBody();

        SseWriter sse = new SseWriter(os);

        try {
            JSONObject startMsg = new JSONObject();
            startMsg.put("id", "msg-" + UUID.randomUUID().toString().replace("-", "").substring(0, 24));
            startMsg.put("model", modelName);
            startMsg.put("usage", zeroUsage());
            sse.event(new JSONObject().put("type", "message_start").put("message", startMsg));

            JSONObject ollamaReq = new JSONObject();
            ollamaReq.put("model", modelName);
            ollamaReq.put("messages", parsed.ollamaMessages);
            ollamaReq.put("stream", true);
            ollamaReq.put("think", think);

            OllamaClient.chatStream(ollamaReq, new OllamaClient.StreamHandler() {
                @Override
                public void onLine(String line) {
                    try {
                        JSONObject chunk = new JSONObject(line);
                        if (chunk.has("error")) {
                            fail(sse, chunk.optString("error", "unknown error"));
                            return;
                        }
                        boolean done = chunk.optBoolean("done", false);
                        JSONObject msg = chunk.optJSONObject("message");
                        if (msg != null) {
                            String thinkingText = msg.optString("thinking", "");
                            if (!thinkingText.isEmpty()) sse.thinkingDelta(thinkingText);

                            String content = msg.optString("content", "");
                            if (!content.isEmpty()) sse.textDelta(content);
                        }
                        if (done) finish(sse, chunk.optString("done_reason", "stop"));
                    } catch (Exception e) {
                        fail(sse, "parse chunk failed: " + e.getMessage());
                    }
                }
                @Override public void onEnd() { finish(sse, "stop"); }
                @Override public void onError(Throwable t) { fail(sse, t.getMessage() == null ? t.toString() : t.getMessage()); }
            });
        } catch (Exception e) {
            fail(sse, "send to ollama failed: " + e.getMessage());
        }
    }

    // ============================================================
    //  Логика команды help
    // ============================================================

    private static void handleHelpCommand(HttpExchange ex) throws IOException {
        ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.getResponseHeaders().set("Connection", "keep-alive");
        ex.getResponseHeaders().set("X-Accel-Buffering", "no");
        ex.sendResponseHeaders(200, 0);

        OutputStream os = ex.getResponseBody();
        SseWriter sse = new SseWriter(os);

        try {
            JSONObject startMsg = new JSONObject();
            startMsg.put("id", "msg-" + UUID.randomUUID().toString().replace("-", "").substring(0, 24));
            startMsg.put("model", "system");
            startMsg.put("usage", zeroUsage());
            sse.event(new JSONObject().put("type", "message_start").put("message", startMsg));

            String helpText = """
                    ### Available Commands

                    | Command | Description |
                    |---|---|
                    | `help` | Show this help message |
                    | `sh: <cmd>` / `cmd: <cmd>` | Execute a system command (e.g., `sh: ls -la`). |
                    | `sh: kill` / `sh: stop` | Force stop the currently running system command. |
                    | `url: <link>` | Fetch content from a URL. Text is extracted, images are passed to vision models. |
                    | `model: list` | List available Ollama models, their sizes, and capabilities. |
                    | `model: <name>` | Switch the active model for all sessions (resets on server restart). |

                    **Note:** In Embedding mode (when a model like `nomic-embed-text` is active), any text sent will be converted to a vector of numbers.
                    """;

            sse.textDelta(helpText);
            finish(sse, "end_turn");
        } catch (Exception e) {
            fail(sse, "Help command failed: " + e.getMessage());
        }
    }

    // ============================================================
    //  Логика эмбеддингов
    // ============================================================

    private static void handleEmbedding(HttpExchange ex, String modelName, String text) throws IOException {
        System.out.println("[EMBED] Generating vector for text length=" + text.length() + " using model=" + modelName);

        ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.getResponseHeaders().set("Connection", "keep-alive");
        ex.getResponseHeaders().set("X-Accel-Buffering", "no");
        ex.sendResponseHeaders(200, 0);

        OutputStream os = ex.getResponseBody();
        SseWriter sse = new SseWriter(os);

        try {
            JSONObject startMsg = new JSONObject();
            startMsg.put("id", "msg-" + UUID.randomUUID().toString().replace("-", "").substring(0, 24));
            startMsg.put("model", modelName);
            startMsg.put("usage", zeroUsage());
            sse.event(new JSONObject().put("type", "message_start").put("message", startMsg));

            try {
                JSONArray vector = OllamaClient.embed(modelName, text);
                // Форматируем массив для читаемости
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

            finish(sse, "end_turn");
        } catch (Exception e) {
            fail(sse, "Embedding error: " + e.getMessage());
        }
    }

    // ============================================================
    //  Логика моделей
    // ============================================================

    private static void handleModelCommand(HttpExchange ex, String args) throws IOException {
        ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.getResponseHeaders().set("Connection", "keep-alive");
        ex.getResponseHeaders().set("X-Accel-Buffering", "no");
        ex.sendResponseHeaders(200, 0);

        OutputStream os = ex.getResponseBody();
        SseWriter sse = new SseWriter(os);

        try {
            JSONObject startMsg = new JSONObject();
            startMsg.put("id", "msg-" + UUID.randomUUID().toString().replace("-", "").substring(0, 24));
            startMsg.put("model", "system");
            startMsg.put("usage", zeroUsage());
            sse.event(new JSONObject().put("type", "message_start").put("message", startMsg));

            List<OllamaClient.ModelInfo> installed = OllamaClient.getModelsInfo();
            String current = RuntimeState.getActiveModel();

            if (args.isEmpty() || args.equalsIgnoreCase("list")) {
                StringBuilder sb = new StringBuilder();
                sb.append("**Current active model:** `").append(current).append("`\n\n");
                sb.append("| Model Name | Size | Capabilities |\n");
                sb.append("|---|---|---|\n");

                if (installed.isEmpty()) {
                    sb.append("*No models found or Ollama is unreachable.*");
                } else {
                    for (OllamaClient.ModelInfo m : installed) {
                        String sizeStr = formatSize(m.sizeBytes);

                        List<String> caps = new ArrayList<>();
                        String lower = m.name.toLowerCase();
                        if (m.isEmbedding) {
                            caps.add("emb");
                        } else {
                            caps.add("txt");
                            if (lower.contains("llava") || lower.contains("vision") || lower.contains("bakllava") || lower.contains("moondream")) {
                                caps.add("img");
                            }
                        }

                        sb.append("| `").append(m.name).append("` ");
                        if (m.name.equals(current)) sb.append("**(active)** ");
                        sb.append("| ").append(sizeStr).append(" | ").append(String.join(", ", caps)).append(" |\n");
                    }
                }
                sse.textDelta(sb.toString());
            } else {
                String newModel = args.trim();
                boolean found = installed.stream().anyMatch(m -> m.name.equals(newModel));

                if (found) {
                    boolean forceEmb = newModel.toLowerCase().contains("embed") || newModel.toLowerCase().contains("bert");
                    RuntimeState.setActiveModel(newModel, forceEmb);
                    sse.textDelta("✅ Model successfully changed to: `" + newModel + "`" +
                            (RuntimeState.isEmbeddingMode() ? " (Embedding mode)" : ""));
                } else {
                    sse.textDelta("❌ Model `" + newModel + "` is not installed in Ollama.\n\n**Available models:**\n");
                    for (OllamaClient.ModelInfo m : installed) {
                        sse.textDelta("- `" + m.name + "`\n");
                    }
                }
            }

            finish(sse, "end_turn");
        } catch (Exception e) {
            fail(sse, "Model command failed: " + e.getMessage());
        }
    }

    private static String formatSize(long bytes) {
        if (bytes <= 0) return "unknown";
        double gb = bytes / 1024.0 / 1024.0 / 1024.0;
        if (gb >= 1.0) {
            return String.format(Locale.ROOT, "%.2f GB", gb);
        } else {
            return String.format(Locale.ROOT, "%.0f MB", gb * 1024);
        }
    }

    // ============================================================
    //  Логика выполнения системных команд (sh: / cmd:)
    // ============================================================

    private static void handleSystemCommand(HttpExchange ex, String command) throws IOException {
        if (command.equalsIgnoreCase("kill") || command.equalsIgnoreCase("stop")) {
            CommandExecutor.killCurrent();
        }

        System.out.println("[CMD] Executing: " + command);
        ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.getResponseHeaders().set("Connection", "keep-alive");
        ex.getResponseHeaders().set("X-Accel-Buffering", "no");
        ex.sendResponseHeaders(200, 0);

        OutputStream os = ex.getResponseBody();
        SseWriter sse = new SseWriter(os);

        try {
            JSONObject startMsg = new JSONObject();
            startMsg.put("id", "msg-" + UUID.randomUUID().toString().replace("-", "").substring(0, 24));
            startMsg.put("model", "terminal");
            startMsg.put("usage", zeroUsage());
            sse.event(new JSONObject().put("type", "message_start").put("message", startMsg));

            if (command.equalsIgnoreCase("kill") || command.equalsIgnoreCase("stop")) {
                sse.textDelta("```text\n[Previous process killed]\n```");
            } else {
                sse.textDelta("```bash\n");
                CommandExecutor.execute(command, CMD_TIMEOUT_SECONDS, sse::textDelta, () -> sse.closed);
                sse.textDelta("\n```");
            }

            finish(sse, "end_turn");
        } catch (Exception e) {
            fail(sse, "Command execution failed: " + e.getMessage());
        }
    }

    // ============================================================
    //  Логика загрузки контента по URL (url:)
    // ============================================================

    private static void handleUrlFetch(HttpExchange ex, String url) throws IOException {
        System.out.println("[URL] Fetching: " + url);
        ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.getResponseHeaders().set("Connection", "keep-alive");
        ex.getResponseHeaders().set("X-Accel-Buffering", "no");
        ex.sendResponseHeaders(200, 0);

        OutputStream os = ex.getResponseBody();
        SseWriter sse = new SseWriter(os);

        try {
            JSONObject startMsg = new JSONObject();
            startMsg.put("id", "msg-" + UUID.randomUUID().toString().replace("-", "").substring(0, 24));
            startMsg.put("model", "url-fetcher");
            startMsg.put("usage", zeroUsage());
            sse.event(new JSONObject().put("type", "message_start").put("message", startMsg));

            UrlFetcher.Result res = UrlFetcher.fetch(url);

            if (res.base64Image != null) {
                sse.textDelta("![Image](" + url + ")");
            } else if (res.text != null) {
                sse.textDelta("```text\n" + res.text + "\n```");
            } else {
                sse.textDelta("Failed to load content from: " + url);
            }

            finish(sse, "end_turn");
        } catch (Exception e) {
            fail(sse, "URL fetch failed: " + e.getMessage());
        }
    }

    // ============================================================
    //  Вспомогательные методы (без изменений)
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

    private static void finish(SseWriter sse, String ollamaDoneReason) {
        if (sse.closed) return;
        String stopReason = "length".equals(ollamaDoneReason) ? "max_tokens" : "end_turn";
        try {
            sse.closeCurrentBlock();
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

    private static final class SseWriter {
        private final OutputStream os;
        private final Object lock = new Object();
        volatile boolean closed = false;
        private int blockIndex = -1;
        private String blockType = null;

        SseWriter(OutputStream os) { this.os = os; }

        void event(JSONObject payload) {
            if (closed) return;
            synchronized (lock) {
                if (closed) return;
                try {
                    os.write(("data: " + payload.toString() + "\n\n").getBytes(StandardCharsets.UTF_8));
                    os.flush();
                } catch (IOException e) {
                    closed = true;
                    try { os.close(); } catch (IOException ignored) {}
                }
            }
        }

        private void ensureBlock(String type, JSONObject contentBlock) {
            if (blockType != null && blockType.equals(type)) return;
            closeCurrentBlock();
            blockIndex++;
            blockType = type;
            event(new JSONObject()
                    .put("type", "content_block_start")
                    .put("index", blockIndex)
                    .put("content_block", contentBlock));
        }

        void closeCurrentBlock() {
            if (blockType == null) return;
            event(new JSONObject().put("type", "content_block_stop").put("index", blockIndex));
            blockType = null;
        }

        void thinkingDelta(String text) {
            if (closed) return;
            ensureBlock("thinking", new JSONObject().put("type", "thinking").put("thinking", ""));
            event(new JSONObject()
                    .put("type", "content_block_delta")
                    .put("index", blockIndex)
                    .put("delta", new JSONObject().put("type", "thinking_delta").put("thinking", text)));
        }

        void textDelta(String text) {
            if (closed) return;
            ensureBlock("text", new JSONObject().put("type", "text").put("text", ""));
            event(new JSONObject()
                    .put("type", "content_block_delta")
                    .put("index", blockIndex)
                    .put("delta", new JSONObject().put("type", "text_delta").put("text", text)));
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