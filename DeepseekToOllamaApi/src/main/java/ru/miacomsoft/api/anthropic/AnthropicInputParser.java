package ru.miacomsoft.api.anthropic;

import org.json.JSONArray;
import org.json.JSONObject;
import ru.miacomsoft.api.core.FileRegistry;
import ru.miacomsoft.api.hermes.HermesPrompt;
import ru.miacomsoft.api.utils.AppConfig;
import ru.miacomsoft.api.utils.UrlFetcher;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Парсинг Anthropic messages[] → Ollama messages[].
 *
 * Что делает parse():
 *   - отделяет "latest_reminder" от обычной истории;
 *   - вставляет system-промпт: [FETCH-PROTOCOL] в text-режиме,
 *     [SYSTEM INSTRUCTION: TOOL MODE] в tool-режиме;
 *   - обрезает историю по бюджету символов (MAX_PROMPT_CHARS),
 *     оставляя минимум MIN_KEEP_MESSAGES;
 *   - собирает user-сообщения: текст + inline-документы (для последнего user)
 *     + базовые пометки о вложенных файлах для истории;
 *   - подтягивает картинки из FileRegistry и по URL (markdown ![..](..));
 *   - собирает assistant-сообщения (усечение до MAX_ASSISTANT_CHARS).
 *
 * getLastUserText()/replaceLastUserContent() — публичные helpers, используются
 * оркестратором для предварительной экспансии контекста ДО parse().
 */
public final class AnthropicInputParser {

    public static final int MAX_ASSISTANT_CHARS       = 4000;
    public static final int MAX_USER_CHARS            = 8000;
    public static final int MAX_USER_CHARS_WITH_FILES = 64000;
    public static final int MAX_INLINE_FILE_CHARS     = 15000;
    public static final int MAX_PROMPT_CHARS          = 6000;
    public static final int MIN_KEEP_MESSAGES         = 4;

    private AnthropicInputParser() {}

    public static final class ParsedInput {
        public JSONArray ollamaMessages = new JSONArray();
        public int historyCount = 0;
        public int omittedCount = 0;
        public int inlineDocCount = 0;
    }

    public static final class InvalidRequest extends Exception {
        public InvalidRequest(String msg) { super(msg); }
    }

    public static ParsedInput parse(JSONObject req, boolean isToolMode) throws InvalidRequest {
        ParsedInput out = new ParsedInput();

        JSONArray messages = req.optJSONArray("messages");
        if (messages == null) throw new InvalidRequest("missing 'messages'");

        String systemText = isToolMode
                ? HermesPrompt.withToolMode(req.optString("system", "").trim())
                : AnthropicPrompt.fetchProtocol(req.optString("system", "").trim());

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

            } else {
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

    /** Извлекает текст последнего user-сообщения (без изменений в req). */
    public static String getLastUserText(JSONObject req) {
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

    /** Перезаписывает текст последнего user-сообщения в req (in-place). */
    public static void replaceLastUserContent(JSONObject req, String newContent) {
        JSONArray messages = req.optJSONArray("messages");
        if (messages == null) return;
        for (int i = messages.length() - 1; i >= 0; i--) {
            JSONObject m = messages.optJSONObject(i);
            if (m == null) continue;
            if (!"user".equals(m.optString("role", ""))) continue;

            Object content = m.opt("content");
            if (content instanceof JSONArray parts) {
                for (int j = 0; j < parts.length(); j++) {
                    JSONObject p = parts.optJSONObject(j);
                    if (p != null && "text".equals(p.optString("type", ""))) {
                        p.put("text", newContent);
                        return;
                    }
                }
                JSONObject head = new JSONObject();
                head.put("type", "text");
                head.put("text", newContent);
                parts.put(0, head);
            } else {
                m.put("content", newContent);
            }
            return;
        }
    }

    // ============================================================
    //  Внутренние helpers
    // ============================================================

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