package ru.miacomsoft.api;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Универсальный парсер tool-call'ов от LLM.
 *
 * Поддерживает три источника:
 *   1. Ollama native tool_calls (когда клиент передал `tools` в запросе и
 *      модель вернула структурированный вызов).
 *   2. Текстовый JSON-вызов вида:
 *        [{"tool_call": {"function": "list_directory", "arguments": {"path": "C:\\!del"}}}]
 *      (такое часто генерирует модель, когда ей описали инструменты в system-prompt,
 *      но не передали их в поле `tools` запроса).
 *   3. Обычные [FETCH]-директивы (парсятся отдельно, здесь не участвуют).
 *
 * Каждый tool-call маппится в нашу внутреннюю директиву (exec:/show:/grep:)
 * с помощью toDirective(), после чего FetchOrchestrator обрабатывает её
 * точно так же, как если бы пользователь/LLM написали `[FETCH] ...`.
 */
public final class LlmToolCall {

    public final String name;
    public final JSONObject args;

    public LlmToolCall(String name, JSONObject args) {
        this.name = name;
        this.args = args == null ? new JSONObject() : args;
    }

    // ============================================================
    //  Парсер 1: Ollama native tool_calls
    // ============================================================

    public static List<LlmToolCall> parseOllama(JSONArray arr) {
        List<LlmToolCall> list = new ArrayList<>();
        if (arr == null) return list;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject tc = arr.optJSONObject(i);
            if (tc == null) continue;
            JSONObject fn = tc.optJSONObject("function");
            if (fn == null) continue;
            String name = fn.optString("name", "");
            if (name.isEmpty()) continue;
            JSONObject args = fn.optJSONObject("arguments");
            if (args == null) {
                try {
                    args = new JSONObject(fn.optString("arguments", "{}"));
                } catch (Exception e) {
                    args = new JSONObject();
                }
            }
            list.add(new LlmToolCall(name, args));
        }
        return list;
    }

    // ============================================================
    //  Парсер 2: текстовый JSON-вызов
    // ============================================================

    private static final Pattern TEXT_TOOL_CALL = Pattern.compile(
            "\\{\\s*\"tool_call\"\\s*:\\s*\\{\\s*\"function\"\\s*:\\s*\"([^\"]+)\"\\s*,\\s*\"arguments\"\\s*:\\s*(\\{.*?\\})\\s*\\}\\s*\\}",
            Pattern.DOTALL);

    public static List<LlmToolCall> parseText(String text) {
        List<LlmToolCall> list = new ArrayList<>();
        if (text == null || text.isEmpty()) return list;
        Matcher m = TEXT_TOOL_CALL.matcher(text);
        while (m.find()) {
            String name = m.group(1);
            String argsStr = m.group(2);
            try {
                JSONObject args = new JSONObject(argsStr);
                list.add(new LlmToolCall(name, args));
            } catch (Exception ignored) {}
        }
        return list;
    }

    /**
     * Извлекает "сырой" JSON-массив tool-call'ов из текста ответа
     * (для удаления из видимой части, если нужно).
     */
    public static final Pattern RAW_JSON_BLOCK = Pattern.compile(
            "```(?:json)?\\s*(\\[\\s*\\{\\s*\"tool_call\".*?\\])\\s*```", Pattern.DOTALL);

    public static String stripTextToolCalls(String text) {
        if (text == null) return "";
        return RAW_JSON_BLOCK.matcher(text).replaceAll("").trim();
    }

    // ============================================================
    //  Маппинг в наши внутренние директивы
    // ============================================================

    /**
     * Превращает tool-call в строку директивы, которую понимает ContextExpander.
     * Возвращает null, если инструмент неизвестен.
     */
    public String toDirective() {
        String lname = name == null ? "" : name.toLowerCase().trim();

        // list_directory -> exec:dir <path>
        if (lname.equals("list_directory") || lname.equals("list_dir") || lname.equals("ls")
                || lname.equals("dir")) {
            String p = args.optString("path", args.optString("directory", ".")).trim();
            if (p.isEmpty()) p = ".";
            return "exec:dir " + p;
        }

        // read_file -> show:<path> (чтобы пользователь видел содержимое)
        if (lname.equals("read_file") || lname.equals("read") || lname.equals("cat")
                || lname.equals("view_file")) {
            String p = args.optString("path", args.optString("file", "")).trim();
            if (p.isEmpty()) return null;
            return "show:" + p;
        }

        // search_files -> grep:<pattern> in <path>
        if (lname.equals("search_files") || lname.equals("grep") || lname.equals("find_in_files")
                || lname.equals("search")) {
            String p = args.optString("pattern", args.optString("query", args.optString("text", ""))).trim();
            String path = args.optString("path", args.optString("directory", ".")).trim();
            if (p.isEmpty()) return null;
            if (path.isEmpty()) path = ".";
            return "grep:" + p + " in " + path;
        }

        // execute_command -> exec:<cmd>
        if (lname.equals("execute_command") || lname.equals("exec") || lname.equals("run_command")
                || lname.equals("shell") || lname.equals("cmd")) {
            String cmd = args.optString("command", args.optString("cmd", "")).trim();
            if (cmd.isEmpty()) return null;
            return "exec:" + cmd;
        }

        // curl / fetch_url -> curl:<args>
        if (lname.equals("fetch_url") || lname.equals("curl") || lname.equals("http_get")) {
            String url = args.optString("url", "").trim();
            if (url.isEmpty()) return null;
            return "curl:" + url;
        }

        return null; // неизвестный инструмент
    }
}