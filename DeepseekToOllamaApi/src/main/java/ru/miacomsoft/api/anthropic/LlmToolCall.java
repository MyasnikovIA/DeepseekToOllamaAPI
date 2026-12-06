package ru.miacomsoft.api.anthropic;

import org.json.JSONArray;
import org.json.JSONObject;
import ru.miacomsoft.api.commands.CommandExecutor;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
    //  Парсер 2: Текстовые tool-call'ы (Hermes, DeepSeek и др.)
    // ============================================================
    public static List<LlmToolCall> parseText(String text) {
        List<LlmToolCall> list = new ArrayList<>();
        if (text == null || text.isEmpty()) return list;

        // 1. Ищем XML-теги <tool_call> ... </tool_call>
        Matcher mXml = Pattern.compile("<tool_call>(.*?)</tool_call>", Pattern.DOTALL).matcher(text);
        while (mXml.find()) {
            parseJsonBlock(mXml.group(1).trim(), list);
        }
        if (!list.isEmpty()) return list;

        // 2. Ищем markdown-блоки ```json ... ``` (модели любят их использовать)
        Matcher mCode = Pattern.compile("```(?:json)?\\s*(\\{.*?\\})\\s*```", Pattern.DOTALL).matcher(text);
        while (mCode.find()) {
            parseJsonBlock(mCode.group(1).trim(), list);
        }
        if (!list.isEmpty()) return list;

        // 3. Фоллбэк: ищем просто объекты, содержащие "tool" или "name"
        // Используем не жадный поиск до последней скобки
        Matcher mJson = Pattern.compile("\\{\\s*\"(?:tool|name|function)\"\\s*:.*?\\}", Pattern.DOTALL).matcher(text);
        while (mJson.find()) {
            parseJsonBlock(mJson.group(), list);
        }

        return list;
    }

    private static void parseJsonBlock(String jsonStr, List<LlmToolCall> list) {
        try {
            JSONObject obj = new JSONObject(jsonStr);

            String name = obj.optString("tool", obj.optString("name", obj.optString("function", "")));
            if (name.isEmpty()) {
                JSONObject tc = obj.optJSONObject("tool_call");
                if (tc != null) {
                    name = tc.optString("name", tc.optString("function", ""));
                    if (name.isEmpty() && tc.has("function")) {
                        JSONObject fn = tc.optJSONObject("function");
                        if (fn != null) name = fn.optString("name", "");
                    }
                }
            }

            if (!name.isEmpty()) {
                JSONObject args = new JSONObject();
                Object argsObj = obj.opt("args");
                if (argsObj == null) argsObj = obj.opt("arguments");

                if (argsObj instanceof JSONObject) {
                    args = (JSONObject) argsObj;
                } else if (argsObj instanceof JSONArray) {
                    JSONArray arr = (JSONArray) argsObj;
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < arr.length(); i++) {
                        if (i > 0) sb.append(" ");
                        sb.append(arr.optString(i));
                    }
                    String arrStr = sb.toString();
                    String lname = name.toLowerCase();
                    if (lname.contains("exec") || lname.contains("command") || lname.contains("shell") || lname.contains("cmd")) {
                        args.put("command", arrStr);
                    } else {
                        if (arr.length() > 0) args.put("path", arr.optString(0));
                    }
                }

                if (args.isEmpty()) {
                    if (obj.has("target")) args.put("path", obj.optString("target"));
                    if (obj.has("path")) args.put("path", obj.optString("path"));
                    if (obj.has("query")) args.put("query", obj.optString("query"));
                    if (obj.has("command")) args.put("command", obj.optString("command"));
                }

                list.add(new LlmToolCall(name, args));
            }
        } catch (Exception ignored) {}
    }

    // ============================================================
    //  Маппинг в наши внутренние директивы
    // ============================================================
    public String toDirective() {
        String lname = name == null ? "" : name.toLowerCase().trim();
        boolean isWin = CommandExecutor.isWindows();

        String path = args.optString("path", args.optString("target", args.optString("directory", "."))).trim();
        // Очищаем путь от лишнего экранирования, которое любит добавлять модель
        if (isWin) {
            path = path.replace("\\\\\\\\", "\\").replace("\\\\", "\\");
        }

        // list_directory / glob -> exec:dir / exec:ls
        if (lname.equals("list_directory") || lname.equals("list_dir") || lname.equals("ls") || lname.equals("dir")) {
            if (path.isEmpty()) path = ".";
            return "exec:" + (isWin ? "dir " : "ls -la ") + path;
        }
        if (lname.equals("glob")) {
            path = path.replaceAll("[\\*\\?].*$", "").trim();
            if (path.isEmpty()) path = ".";
            return "exec:" + (isWin ? "dir " : "ls ") + path;
        }

        // read_file -> show:<path>
        if (lname.equals("read_file") || lname.equals("read") || lname.equals("cat") || lname.equals("view_file")) {
            if (path.isEmpty()) return null;
            return "show:" + path;
        }

        // search_files -> grep:<pattern> in <path>
        if (lname.equals("search_files") || lname.equals("grep") || lname.equals("find_in_files") || lname.equals("search")) {
            String p = args.optString("pattern", args.optString("query", args.optString("text", ""))).trim();
            if (p.isEmpty()) return null;
            if (path.isEmpty()) path = ".";
            return "grep:" + p + " in " + path;
        }

        // execute_command -> exec:<cmd>
        if (lname.equals("execute_command") || lname.equals("exec") || lname.equals("run_command") || lname.equals("shell") || lname.equals("cmd")) {
            String cmd = args.optString("command", args.optString("cmd", "")).trim();
            if (cmd.isEmpty()) return null;
            // Очищаем команду от лишних слешей тоже
            if (isWin) cmd = cmd.replace("\\\\\\\\", "\\");
            return "exec:" + cmd;
        }

        // fetch_url -> curl:<args>
        if (lname.equals("fetch_url") || lname.equals("curl") || lname.equals("http_get")) {
            String url = args.optString("url", "").trim();
            if (url.isEmpty()) return null;
            return "curl:" + url;
        }

        return null;
    }
}