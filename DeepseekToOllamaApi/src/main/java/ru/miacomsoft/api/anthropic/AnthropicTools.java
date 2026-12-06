package ru.miacomsoft.api.anthropic;

import org.json.JSONArray;
import org.json.JSONObject;
import ru.miacomsoft.api.db.DbRegistry;
import ru.miacomsoft.api.utils.AppConfig;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;

/**
 * Работа с массивом tools[] Anthropic-запроса.
 *
 *  - sanitize()           — отбрасывает несовместимые элементы (не "function",
 *                           без "function", без "name"), нормализует parameters
 *                           до { type:"object", properties:{} };
 *  - maybeInjectDbTool()  — добавляет query_database, если allow_llm_db=true,
 *                           DbRegistry не пуст, есть tools[] и query_database
 *                           ещё не объявлен клиентом.
 *
 * Memory-tools (recall_memory/remember_memory) сюда намеренно НЕ входят —
 * ими занимается ru.miacomsoft.api.memory.MemoryTools.maybeInject(), который
 * вызывается оркестратором отдельной строкой. Это разделяет обязанности:
 * AnthropicTools ничего не знает про память, MemoryTools ничего не знает
 * про tools[]-формат конкретного протокола.
 */
public final class AnthropicTools {

    private AnthropicTools() {}

    public static JSONArray sanitize(JSONArray originalTools) {
        if (originalTools == null) return null;
        JSONArray clean = new JSONArray();

        for (int i = 0; i < originalTools.length(); i++) {
            JSONObject t = originalTools.optJSONObject(i);
            if (t == null) continue;

            String type = t.optString("type", "");
            if (!"function".equals(type)) {
                Log.warn(LogSubsystem.MSG, "Dropping unsupported tool type: " + type);
                continue;
            }

            JSONObject fn = t.optJSONObject("function");
            if (fn == null) {
                Log.warn(LogSubsystem.MSG, "Dropping tool without function object");
                continue;
            }

            String name = fn.optString("name", "");
            if (name.isEmpty()) {
                Log.warn(LogSubsystem.MSG, "Dropping tool without name");
                continue;
            }

            Object paramsObj = fn.opt("parameters");
            if (!(paramsObj instanceof JSONObject)) {
                JSONObject params = new JSONObject();
                params.put("type", "object");
                params.put("properties", new JSONObject());
                fn.put("parameters", params);
            }

            JSONObject cleanTool = new JSONObject();
            cleanTool.put("type", "function");
            cleanTool.put("function", fn);
            clean.put(cleanTool);
        }
        return clean;
    }

    public static JSONArray maybeInjectDbTool(JSONArray tools) {
        AppConfig cfg = AppConfig.current();
        if (!cfg.allowLlmDb) return tools;
        if (DbRegistry.isEmpty()) return tools;
        if (tools == null || tools.length() == 0) return tools;

        for (int i = 0; i < tools.length(); i++) {
            JSONObject t = tools.optJSONObject(i);
            if (t == null) continue;
            JSONObject fn = t.optJSONObject("function");
            if (fn != null && "query_database".equals(fn.optString("name", ""))) {
                return tools;
            }
        }

        JSONObject tool = new JSONObject();
        tool.put("type", "function");

        JSONObject fn = new JSONObject();
        fn.put("name", "query_database");
        fn.put("description",
                "Execute a SQL query against a named database connection registered in the proxy. "
                        + "See DATABASES block in the system prompt for available connections. "
                        + (cfg.allowLlmDbWrite ? "Write queries allowed." : "Read-only: SELECT/SHOW/DESCRIBE only."));

        JSONObject params = new JSONObject();
        params.put("type", "object");

        JSONObject props = new JSONObject();
        JSONObject conn = new JSONObject();
        conn.put("type", "string");
        conn.put("description", "Connection name from the DATABASES list (e.g. \"prod\")");
        props.put("connection", conn);

        JSONObject sql = new JSONObject();
        sql.put("type", "string");
        sql.put("description", "SQL query (SELECT/SHOW/DESCRIBE or DML if allowed)");
        props.put("sql", sql);

        params.put("properties", props);

        JSONArray required = new JSONArray();
        required.put("connection");
        required.put("sql");
        params.put("required", required);

        fn.put("parameters", params);
        tool.put("function", fn);

        JSONArray result = new JSONArray();
        for (int i = 0; i < tools.length(); i++) result.put(tools.get(i));
        result.put(tool);

        Log.info(LogSubsystem.MSG, "auto-injected tool: query_database (anthropic)");
        return result;
    }
}