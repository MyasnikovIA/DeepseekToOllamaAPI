package ru.miacomsoft.api.anthropic;

import org.json.JSONArray;
import org.json.JSONObject;
import ru.miacomsoft.api.commands.CommandExecutor;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class LlmToolCall {

    public final String name;
    public final JSONObject args;

    public LlmToolCall(String name, JSONObject args) {
        this.name = name;
        this.args = args == null ? new JSONObject() : args;
    }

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

    public static List<LlmToolCall> parseText(String text) {
        List<LlmToolCall> list = new ArrayList<>();
        if (text == null || text.isEmpty()) return list;

        Matcher mXml = Pattern.compile("<tool_call>(.*?)</tool_call>", Pattern.DOTALL).matcher(text);
        while (mXml.find()) {
            parseJsonBlock(mXml.group(1).trim(), list);
        }
        if (!list.isEmpty()) return list;

        Matcher mCode = Pattern.compile("```(?:json)?\\s*(\\{.*?\\})\\s*```", Pattern.DOTALL).matcher(text);
        while (mCode.find()) {
            parseJsonBlock(mCode.group(1).trim(), list);
        }
        if (!list.isEmpty()) return list;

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
                    String lname = name.toLowerCase(Locale.ROOT);
                    if (lname.contains("exec") || lname.contains("command")
                            || lname.contains("shell") || lname.contains("cmd")) {
                        args.put("command", arrStr);
                    } else if (lname.contains("python") || lname.contains("py")) {
                        // execute_python / run_python: ["<code>"] — single string arg
                        if (arr.length() > 0) args.put("code", arr.optString(0));
                    } else if (lname.contains("sql") || lname.contains("query")
                            || lname.contains("db")) {
                        if (arr.length() > 0) args.put("connection", arr.optString(0));
                        if (arr.length() > 1) args.put("sql", arr.optString(1));
                    } else if (lname.contains("memory")) {
                        // recall_memory / remember_memory с массивом args:
                        //   ["key", "prod-db"]              → mode=key, query=prod-db
                        //   ["search", "prod"]              → mode=search, query=prod
                        //   ["prod-db", "jdbc:..."]         → remember_memory: key/value
                        if (lname.contains("remember")) {
                            if (arr.length() > 0) args.put("key", arr.optString(0));
                            if (arr.length() > 1) args.put("value", arr.optString(1));
                            if (arr.length() > 2) args.put("category", arr.optString(2));
                        } else {
                            if (arr.length() > 0) args.put("mode", arr.optString(0));
                            if (arr.length() > 1) args.put("query", arr.optString(1));
                        }
                    } else {
                        if (arr.length() > 0) args.put("path", arr.optString(0));
                    }
                }

                if (args.isEmpty()) {
                    if (obj.has("target")) args.put("path", obj.optString("target"));
                    if (obj.has("path")) args.put("path", obj.optString("path"));
                    if (obj.has("query")) args.put("query", obj.optString("query"));
                    if (obj.has("command")) args.put("command", obj.optString("command"));
                    if (obj.has("connection")) args.put("connection", obj.optString("connection"));
                    if (obj.has("sql")) args.put("sql", obj.optString("sql"));
                    if (obj.has("db")) args.put("db", obj.optString("db"));
                    // memory-specific top-level fields
                    if (obj.has("mode")) args.put("mode", obj.optString("mode"));
                    if (obj.has("key")) args.put("key", obj.optString("key"));
                    if (obj.has("value")) args.put("value", obj.optString("value"));
                    if (obj.has("category")) args.put("category", obj.optString("category"));
                    // python-specific top-level fields
                    if (obj.has("code")) args.put("code", obj.optString("code"));
                }

                list.add(new LlmToolCall(name, args));
            }
        } catch (Exception ignored) {}
    }

    public String toDirective() {
        String lname = name == null ? "" : name.toLowerCase(Locale.ROOT).trim();
        boolean isWin = CommandExecutor.isWindows();

        String path = args.optString("path",
                args.optString("target",
                        args.optString("directory", "."))).trim();
        if (isWin) {
            path = path.replace("\\\\\\\\", "\\").replace("\\\\", "\\");
        }

        if (lname.equals("list_directory") || lname.equals("list_dir")
                || lname.equals("ls") || lname.equals("dir")) {
            if (path.isEmpty()) path = ".";
            return "exec:" + (isWin ? "dir " : "ls -la ") + path;
        }
        if (lname.equals("glob")) {
            path = path.replaceAll("[\\*\\?].*$", "").trim();
            if (path.isEmpty()) path = ".";
            return "exec:" + (isWin ? "dir " : "ls ") + path;
        }

        if (lname.equals("read_file") || lname.equals("read")
                || lname.equals("cat") || lname.equals("view_file")) {
            if (path.isEmpty()) return null;
            return "show:" + path;
        }

        if (lname.equals("search_files") || lname.equals("grep")
                || lname.equals("find_in_files") || lname.equals("search")) {
            String p = args.optString("pattern",
                    args.optString("query",
                            args.optString("text", ""))).trim();
            if (p.isEmpty()) return null;
            if (path.isEmpty()) path = ".";
            return "grep:" + p + " in " + path;
        }

        if (lname.equals("execute_command") || lname.equals("exec")
                || lname.equals("run_command") || lname.equals("shell")
                || lname.equals("cmd")) {
            String cmd = args.optString("command", args.optString("cmd", "")).trim();
            if (cmd.isEmpty()) return null;
            if (isWin) cmd = cmd.replace("\\\\\\\\", "\\");
            return "exec:" + cmd;
        }

        // ============================================================
        //  Python execution (Jupyter-like session)
        // ============================================================
        // See hermes/LlmToolCall#toDirective for the rationale behind
        // "python:\n<code>" (clean ⏳ preview + preserved multiline code).
        if (lname.equals("execute_python") || lname.equals("run_python")
                || lname.equals("python_exec") || lname.equals("execute_py")
                || lname.equals("py_exec") || lname.equals("python_code")
                || lname.equals("python")) {
            String code = args.optString("code",
                    args.optString("script",
                            args.optString("source",
                                    args.optString("input",
                                            args.optString("py", "")))));
            if (code.isBlank()) return null;
            return "python:\n" + code;
        }

        if (lname.equals("fetch_url") || lname.equals("curl") || lname.equals("http_get")) {
            String url = args.optString("url", "").trim();
            if (url.isEmpty()) return null;
            return "curl:" + url;
        }

        if (lname.equals("sql") || lname.equals("query_database")
                || lname.equals("run_sql") || lname.equals("execute_sql")
                || lname.equals("db_query") || lname.equals("query_db")) {
            String conn = args.optString("connection",
                    args.optString("db",
                            args.optString("database",
                                    args.optString("name", "")))).trim();
            String sql = args.optString("sql",
                    args.optString("query",
                            args.optString("statement", ""))).trim();
            if (conn.isEmpty() || sql.isEmpty()) return null;
            return "sql:" + conn + " " + sql;
        }

        // recall_memory: { mode: "key"|"search", query: "..." } → recall:key:... / recall:search:...
        if (lname.equals("recall_memory") || lname.equals("memory_recall")
                || lname.equals("recall")) {
            String mode = args.optString("mode", "search").toLowerCase(Locale.ROOT).trim();
            String query = args.optString("query",
                    args.optString("key",
                            args.optString("q", ""))).trim();
            if (query.isEmpty()) return null;
            if ("key".equals(mode)) return "recall:key:" + query;
            return "recall:search:" + query;
        }

        // remember_memory: { key, value, category? } → remember:<key> [<category>] = <value>
        if (lname.equals("remember_memory") || lname.equals("memory_remember")
                || lname.equals("remember")) {
            String key = args.optString("key", args.optString("k", "")).trim();
            String value = args.optString("value",
                    args.optString("v",
                            args.optString("content", ""))).trim();
            String category = args.optString("category", args.optString("cat", "")).trim();
            if (key.isEmpty() || value.isEmpty()) return null;
            if (category.isEmpty() || "text".equalsIgnoreCase(category)) {
                return "remember:" + key + " = " + value;
            }
            return "remember:" + key + " " + category + " = " + value;
        }

        return null;
    }
}