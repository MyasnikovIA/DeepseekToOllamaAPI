package ru.miacomsoft.api.memory;

import org.json.JSONArray;
import org.json.JSONObject;
import ru.miacomsoft.api.utils.AppConfig;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;

/**
 * Общий утилит для инжекта memory-tools в tools[] OpenAI-/Anthropic-совместимых
 * запросов. Вызывается из OpenAIChatHandler и AnthropicMessagesHandler.
 *
 * Логика инжекта:
 *   - если allow_llm_memory=false или MemoryService выключен — ничего не делаем;
 *   - если tools[] == null или пустой — ничего не делаем;
 *   - добавляем recall_memory, если его ещё нет в tools[];
 *   - добавляем remember_memory, если его ещё нет в tools[] И
 *     allow_llm_memory_write=true.
 *
 * Дополнительно: инструмент remember_memory теперь документирует
 * категорию "api_endpoint" (см. MemoryService.autoRegisterApiEndpoint).
 */
public final class MemoryTools {

    public static final String TOOL_RECALL   = "recall_memory";
    public static final String TOOL_REMEMBER = "remember_memory";

    private MemoryTools() {}

    public static JSONArray maybeInject(JSONArray tools, String tag) {
        AppConfig cfg = AppConfig.current();
        if (!cfg.allowLlmMemory) return tools;
        if (!MemoryService.enabled()) return tools;
        if (tools == null || tools.length() == 0) return tools;

        boolean hasRecall = false;
        boolean hasRemember = false;
        for (int i = 0; i < tools.length(); i++) {
            JSONObject t = tools.optJSONObject(i);
            if (t == null) continue;
            JSONObject fn = t.optJSONObject("function");
            if (fn == null) continue;
            String name = fn.optString("name", "");
            if (TOOL_RECALL.equals(name))   hasRecall = true;
            if (TOOL_REMEMBER.equals(name)) hasRemember = true;
        }

        JSONArray result = new JSONArray();
        for (int i = 0; i < tools.length(); i++) result.put(tools.get(i));

        if (!hasRecall) {
            result.put(buildRecallMemoryTool());
            Log.info(LogSubsystem.MSG,
                    "auto-injected tool: " + TOOL_RECALL + " (" + tag + ")");
        }
        if (!hasRemember && cfg.allowLlmMemoryWrite) {
            result.put(buildRememberMemoryTool());
            Log.info(LogSubsystem.MSG,
                    "auto-injected tool: " + TOOL_REMEMBER + " (" + tag + ")");
        }
        return result;
    }

    /** recall_memory: { mode: "key"|"search", query: "..." }. */
    public static JSONObject buildRecallMemoryTool() {
        JSONObject tool = new JSONObject();
        tool.put("type", "function");

        JSONObject fn = new JSONObject();
        fn.put("name", TOOL_RECALL);
        fn.put("description",
                "Retrieve entries from long-term memory (SQLite + embeddings). "
                        + "Use mode=\"key\" for exact key lookup, mode=\"search\" for semantic search. "
                        + "Entries can hold notes, connection parameters, config snippets, "
                        + "API endpoint definitions, command templates.");

        JSONObject params = new JSONObject();
        params.put("type", "object");

        JSONObject props = new JSONObject();

        JSONObject mode = new JSONObject();
        mode.put("type", "string");
        JSONArray modeEnum = new JSONArray();
        modeEnum.put("key");
        modeEnum.put("search");
        mode.put("enum", modeEnum);
        mode.put("description", "key — exact match on key; search — semantic top-K search");
        props.put("mode", mode);

        JSONObject query = new JSONObject();
        query.put("type", "string");
        query.put("description", "Key name (mode=key) or free-text query (mode=search)");
        props.put("query", query);

        params.put("properties", props);

        JSONArray required = new JSONArray();
        required.put("mode");
        required.put("query");
        params.put("required", required);

        fn.put("parameters", params);
        tool.put("function", fn);
        return tool;
    }

    /**
     * remember_memory: { key, value, category? }.
     *
     * Документированные категории:
     *   - "text" (по умолчанию)
     *   - "command"
     *   - "db_connection"   → авто-регистрация в DbRegistry
     *   - "api_endpoint"    → авто-регистрация в ApiEndpointRegistry
     *   - "named_directory" → авто-регистрация в DirectoryRegistry
     */
    public static JSONObject buildRememberMemoryTool() {
        JSONObject tool = new JSONObject();
        tool.put("type", "function");

        JSONObject fn = new JSONObject();
        fn.put("name", TOOL_REMEMBER);
        fn.put("description",
                "Persist a key→value entry in long-term memory. "
                        + "Categories: \"text\" (default), \"command\", "
                        + "\"db_connection\", \"api_endpoint\", \"named_directory\". "
                        + "Use category=\"db_connection\" with value like "
                        + "\"jdbc:<url> user=<u> password=<p> [type=<t>]\" — the DB connection "
                        + "will be auto-registered and survive proxy restarts. "
                        + "Use category=\"api_endpoint\" with value like "
                        + "\"url=<url> [api_key=<key>]\" — the LLM-API endpoint will be auto-registered "
                        + "and available via `model:use <key> <model>` and `model:list`. "
                        + "Use category=\"named_directory\" with value like \"C:\\\\path\\\\to\\\\dir\".");

        JSONObject params = new JSONObject();
        params.put("type", "object");

        JSONObject props = new JSONObject();

        JSONObject key = new JSONObject();
        key.put("type", "string");
        key.put("description", "Unique key");
        props.put("key", key);

        JSONObject value = new JSONObject();
        value.put("type", "string");
        value.put("description", "Value to store");
        props.put("value", value);

        JSONObject category = new JSONObject();
        category.put("type", "string");
        category.put("description",
                "Optional category tag. Use \"db_connection\" for JDBC connection strings, "
                        + "\"api_endpoint\" for LLM-API endpoints (value: \"url=<url> [api_key=<key>]\"), "
                        + "\"named_directory\" for filesystem directories.");
        props.put("category", category);

        params.put("properties", props);

        JSONArray required = new JSONArray();
        required.put("key");
        required.put("value");
        params.put("required", required);

        fn.put("parameters", params);
        tool.put("function", fn);
        return tool;
    }
}