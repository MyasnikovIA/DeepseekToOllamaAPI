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
 *   - если tools[] == null или пустой — ничего не делаем (память работает только
 *     в tool-режиме; в text-режиме она недоступна для Hermes и доступна для
 *     Anthropic через [FETCH] recall:/remember:);
 *   - добавляем recall_memory, если его ещё нет в tools[];
 *   - добавляем remember_memory, если его ещё нет в tools[] И
 *     allow_llm_memory_write=true.
 *
 * Логика полностью совпадает с прежним AnthropicMessagesHandler.maybeInjectMemoryTools
 * — вынесена сюда, чтобы OpenAI-путь мог её переиспользовать.
 */
public final class MemoryTools {

    public static final String TOOL_RECALL   = "recall_memory";
    public static final String TOOL_REMEMBER = "remember_memory";

    private MemoryTools() {}

    /**
     * Дополняет tools[] инструментами памяти.
     *
     * @param tools исходный JSONArray (может быть null).
     * @param tag   метка для лога ("anthropic" / "openai"), чтобы различать
     *              источники в логах.
     * @return новый JSONArray (или исходный, если ничего не добавлено).
     */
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
                        + "Entries can hold notes, connection parameters, config snippets, command templates.");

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
     * Значение category="db_connection" дополнительно регистрирует
     * подключение в DbRegistry (см. MemoryService.autoRegisterDbConnection).
     */
    public static JSONObject buildRememberMemoryTool() {
        JSONObject tool = new JSONObject();
        tool.put("type", "function");

        JSONObject fn = new JSONObject();
        fn.put("name", TOOL_REMEMBER);
        fn.put("description",
                "Persist a key→value entry in long-term memory. "
                        + "Categories: \"text\" (default), \"command\", \"db_connection\", … . "
                        + "Use category=\"db_connection\" with value like "
                        + "\"jdbc:<url> user=<u> password=<p> [type=<t>]\" — the connection "
                        + "will be auto-registered and will survive proxy restarts.");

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
                "Optional category tag. Use \"db_connection\" for JDBC connection strings.");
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