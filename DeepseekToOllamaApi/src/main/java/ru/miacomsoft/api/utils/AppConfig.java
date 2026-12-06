package ru.miacomsoft.api.utils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public final class AppConfig {

    public static final int    DEFAULT_PORT       = 8082;
    public static final String DEFAULT_OLLAMA_URL = "http://192.168.15.126:11434";
    public static final String DEFAULT_MODEL      = "deepseek-r1:8b";

    public static final boolean DEFAULT_THINK     = true;
    public static final long DEFAULT_MAX_FILE_STORAGE_MB = 256L;

    /** LLM может запрашивать доп. контекст через [FETCH] read:/readdir:/curl:/exec:. */
    public static final boolean DEFAULT_ALLOW_LLM_FETCH    = true;
    /** LLM может выполнять shell-команды через [FETCH] exec:<cmd>. */
    public static final boolean DEFAULT_ALLOW_LLM_EXEC     = true;
    /** Максимум итераций "запрос → fetch → уточнение" на одно сообщение. */
    public static final int     DEFAULT_MAX_FETCH_ITERATIONS = 3;

    /** LLM может обращаться к именованным подключениям БД через sql:<name> <query>. */
    public static final boolean DEFAULT_ALLOW_LLM_DB        = true;
    /** LLM может выполнять write-запросы (INSERT/UPDATE/DELETE/DDL). По умолчанию — только read. */
    public static final boolean DEFAULT_ALLOW_LLM_DB_WRITE  = false;

    /** Модель embedding-векторов по умолчанию. */
    public static final String  DEFAULT_EMBEDDING_MODEL    = "all-minilm:33m";
    /** Путь к файлу SQLite долговременной памяти. */
    public static final String  DEFAULT_MEMORY_DB_PATH     = "memory.sqlite";
    /** Сколько top-K записей возвращать по embedding-поиску. */
    public static final int     DEFAULT_MEMORY_TOP_K       = 5;
    /** Минимальная косинусная близость (0..1). */
    public static final double  DEFAULT_MEMORY_MIN_SCORE   = 0.35;
    /** LLM может ЧИТАТЬ из долговременной памяти через [FETCH] recall:… / tool recall_memory. */
    public static final boolean DEFAULT_ALLOW_LLM_MEMORY   = true;
    /** LLM может ПИСАТЬ в долговременную память через [FETCH] remember:… / tool remember. */
    public static final boolean DEFAULT_ALLOW_LLM_MEMORY_WRITE = true;

    public static final Set<String> DEFAULT_INLINE_EXTENSIONS = Set.of(
            "java", "kt", "kts", "ts", "tsx", "js", "jsx", "mjs",
            "py", "py3", "rb", "go", "rs", "c", "cpp", "cxx", "cc", "h", "hpp", "hh",
            "cs", "php", "swift", "scala", "sh", "bash", "zsh",
            "txt", "md", "markdown", "csv", "tsv", "log",
            "json", "xml", "yaml", "yml", "ini", "toml", "conf", "frm", "dfrm", "mod",
            "html", "htm", "css", "scss", "less", "sql", "properties"
    );

    private static volatile AppConfig current = defaults();

    public final int          port;
    public final String       ollamaUrl;
    public final String       model;
    public final List<String> apiKeys;
    public final Set<String>  inlineExtensions;
    public final boolean      think;
    public final long         maxFileStorageBytes;
    public final String       sourcePath;

    public final boolean      allowLlmFetch;
    public final boolean      allowLlmExec;
    public final int          maxFetchIterations;

    public final boolean      allowLlmDb;
    public final boolean      allowLlmDbWrite;
    public final JSONArray    dbConnections;

    public final String       embeddingModel;
    public final String       memoryDbPath;
    public final int          memoryTopK;
    public final double       memoryMinScore;
    public final boolean      allowLlmMemory;
    public final boolean      allowLlmMemoryWrite;

    private AppConfig(int port, String ollamaUrl, String model,
                      List<String> apiKeys, Set<String> inlineExtensions,
                      boolean think, long maxFileStorageBytes, String sourcePath,
                      boolean allowLlmFetch, boolean allowLlmExec, int maxFetchIterations,
                      boolean allowLlmDb, boolean allowLlmDbWrite, JSONArray dbConnections,
                      String embeddingModel, String memoryDbPath, int memoryTopK,
                      double memoryMinScore, boolean allowLlmMemory, boolean allowLlmMemoryWrite) {
        this.port = port;
        this.ollamaUrl = ollamaUrl;
        this.model = model;
        this.apiKeys = apiKeys;
        this.inlineExtensions = inlineExtensions;
        this.think = think;
        this.maxFileStorageBytes = maxFileStorageBytes;
        this.sourcePath = sourcePath;
        this.allowLlmFetch = allowLlmFetch;
        this.allowLlmExec = allowLlmExec;
        this.maxFetchIterations = maxFetchIterations;
        this.allowLlmDb = allowLlmDb;
        this.allowLlmDbWrite = allowLlmDbWrite;
        this.dbConnections = dbConnections;
        this.embeddingModel = embeddingModel;
        this.memoryDbPath = memoryDbPath;
        this.memoryTopK = memoryTopK;
        this.memoryMinScore = memoryMinScore;
        this.allowLlmMemory = allowLlmMemory;
        this.allowLlmMemoryWrite = allowLlmMemoryWrite;
    }

    public static AppConfig current() { return current; }

    public static void set(AppConfig cfg) {
        if (cfg != null) current = cfg;
    }

    public static AppConfig defaults() {
        return new AppConfig(
                DEFAULT_PORT, DEFAULT_OLLAMA_URL, DEFAULT_MODEL,
                Collections.emptyList(),
                Collections.unmodifiableSet(new LinkedHashSet<>(DEFAULT_INLINE_EXTENSIONS)),
                DEFAULT_THINK,
                DEFAULT_MAX_FILE_STORAGE_MB * 1024 * 1024,
                null,
                DEFAULT_ALLOW_LLM_FETCH,
                DEFAULT_ALLOW_LLM_EXEC,
                DEFAULT_MAX_FETCH_ITERATIONS,
                DEFAULT_ALLOW_LLM_DB,
                DEFAULT_ALLOW_LLM_DB_WRITE,
                new JSONArray(),
                DEFAULT_EMBEDDING_MODEL,
                DEFAULT_MEMORY_DB_PATH,
                DEFAULT_MEMORY_TOP_K,
                DEFAULT_MEMORY_MIN_SCORE,
                DEFAULT_ALLOW_LLM_MEMORY,
                DEFAULT_ALLOW_LLM_MEMORY_WRITE);
    }

    public static AppConfig load(String[] args) {
        Path explicit = explicitPath(args);
        if (explicit != null) {
            return parseFile(explicit, /* required */ true);
        }
        Path jarConfig = jarDir().resolve("config.json");
        if (Files.isRegularFile(jarConfig)) {
            return parseFile(jarConfig, false);
        }
        Path cwdConfig = Paths.get("config.json");
        if (Files.isRegularFile(cwdConfig)) {
            return parseFile(cwdConfig, false);
        }
        return createAndLoadDefault();
    }

    private static AppConfig createAndLoadDefault() {
        Path target = chooseDefaultPath();
        Path abs = target.toAbsolutePath();
        try {
            Path parent = abs.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(target, defaultConfigContent(), StandardCharsets.UTF_8);
            Log.info(LogSubsystem.CONFIG, "файл не найден — создан по умолчанию: " + abs);
        } catch (IOException e) {
            Log.warn(LogSubsystem.CONFIG, "не удалось создать " + abs
                    + ": " + e.getMessage() + " — используются встроенные значения");
            return defaults();
        }
        return parseFile(target, /* required */ false);
    }

    private static Path explicitPath(String[] args) {
        String sysProp = System.getProperty("config");
        if (sysProp != null && !sysProp.isBlank()) {
            return Paths.get(sysProp.trim());
        }
        if (args != null && args.length > 0) {
            for (String a : args) {
                if (a == null || a.isBlank()) continue;
                if (a.startsWith("-")) continue;
                return Paths.get(a);
            }
        }
        return null;
    }

    private static Path chooseDefaultPath() {
        Path jar = jarDir();
        String name = jar.getFileName() == null ? "" : jar.getFileName().toString();
        if ("classes".equals(name) || "test-classes".equals(name)) {
            return Paths.get("config.json");
        }
        return jar.resolve("config.json");
    }

    private static String defaultConfigContent() {
        StringBuilder exts = new StringBuilder();
        List<String> ordered = new ArrayList<>(DEFAULT_INLINE_EXTENSIONS);
        Collections.sort(ordered);
        for (int i = 0; i < ordered.size(); i++) {
            if (i > 0) exts.append(", ");
            exts.append('"').append(ordered.get(i)).append('"');
            if (i > 0 && i % 8 == 0) exts.append("\n    ");
        }

        return "{\n"
                + "  // ============================================================\n"
                + "  //  HTTP-сервер\n"
                + "  // ============================================================\n"
                + "  //\n"
                + "  // Порт, на котором прокси слушает входящие запросы:\n"
                + "  //   http://127.0.0.1:<port>/anthropic/v1/messages  — Anthropic API\n"
                + "  //   http://127.0.0.1:<port>/v1/chat/completions    — OpenAI API (Hermes)\n"
                + "  //\n"
                + "  \"port\": " + DEFAULT_PORT + ",\n"
                + "\n"
                + "  // ============================================================\n"
                + "  //  Ollama\n"
                + "  // ============================================================\n"
                + "  //\n"
                + "  // URL Ollama API — локальный или удалённый (без слэша на конце).\n"
                + "  // Примеры: \"http://127.0.0.1:11434\", \"http://192.168.15.126:11434\"\n"
                + "  //\n"
                + "  \"ollama_url\": \"" + DEFAULT_OLLAMA_URL + "\",\n"
                + "\n"
                + "  // Модель для чата по умолчанию. Должна быть установлена в Ollama\n"
                + "  // (проверить: `model: list` в чате или `ollama list`).\n"
                + "  // При отсутствии — прокси попробует автоалиас по имени.\n"
                + "  \"model\": \"" + DEFAULT_MODEL + "\",\n"
                + "\n"
                + "  // Включать reasoning-режим (thinking), если модель его поддерживает\n"
                + "  // (deepseek-r1, qwen3, ...). Клиент может переопределить через\n"
                + "  // параметр запроса \"think\".\n"
                + "  \"think\": " + DEFAULT_THINK + ",\n"
                + "\n"
                + "  // ============================================================\n"
                + "  //  Долговременная память (RAG: SQLite + embeddings)\n"
                + "  // ============================================================\n"
                + "  //\n"
                + "  // Модель для вычисления embedding-векторов. Должна быть\n"
                + "  // установлена в Ollama (all-minilm, bge-m3, nomic-embed-text, ...).\n"
                + "  // Смена модели инвалидирует семантический поиск по старым записям\n"
                + "  // до их переиндексации.\n"
                + "  \"embedding_model\": \"" + DEFAULT_EMBEDDING_MODEL + "\",\n"
                + "\n"
                + "  // Путь к файлу SQLite с записями памяти. Относительный — от\n"
                + "  // каталога запуска прокси. Здесь хранятся notes, command-шаблоны\n"
                + "  // и подключения к БД (category=\"db_connection\") — последние\n"
                + "  // переживают рестарт и перекрывают одноимённые записи из\n"
                + "  // db_connections ниже (source: config → memory).\n"
                + "  \"memory_db_path\": \"" + DEFAULT_MEMORY_DB_PATH + "\",\n"
                + "\n"
                + "  // Сколько top-K записей возвращать при семантическом поиске\n"
                + "  // (recall_memory, memory: search). Меньше — компактнее, но можно\n"
                + "  // упустить полезную запись.\n"
                + "  \"memory_top_k\": " + DEFAULT_MEMORY_TOP_K + ",\n"
                + "\n"
                + "  // Минимальная косинусная близость (0..1): записи ниже порога\n"
                + "  // не попадают в выдачу. Меньше 0.2 — много шума, больше 0.7 —\n"
                + "  // часто пусто. 0.35 — компромисс.\n"
                + "  \"memory_min_score\": " + DEFAULT_MEMORY_MIN_SCORE + ",\n"
                + "\n"
                + "  // ============================================================\n"
                + "  //  Аутентификация\n"
                + "  // ============================================================\n"
                + "  //\n"
                + "  // Список допустимых API-ключей (x-api-key или Authorization: Bearer).\n"
                + "  // Пустой массив [] — принимается ЛЮБОЙ непустой ключ (удобно локально).\n"
                + "  // Для сетевого развёртывания — задайте явный список, например:\n"
                + "  //   \"api_keys\": [\"sk-your-secret-key\", \"sk-another-key\"]\n"
                + "  \"api_keys\": [],\n"
                + "\n"
                + "  // ============================================================\n"
                + "  //  Разрешения для LLM\n"
                + "  // ============================================================\n"
                + "  //\n"
                + "  // LLM может запрашивать доп. контекст через текстовые директивы\n"
                + "  // [FETCH] read:/readdir:/show:/grep:/curl:/sql:/recall:/remember:.\n"
                + "  // false — блок [FETCH-PROTOCOL] не вставляется в system-промпт,\n"
                + "  // и любые попытки fetch будут отклонены.\n"
                + "  \"allow_llm_fetch\": " + DEFAULT_ALLOW_LLM_FETCH + ",\n"
                + "\n"
                + "  // LLM может выполнять shell-команды через [FETCH] exec:<cmd> или\n"
                + "  // native tool execute_command. ВНИМАНИЕ: команды выполняются\n"
                + "  // с правами процесса прокси. Для недоверенных окружений — false.\n"
                + "  \"allow_llm_exec\": " + DEFAULT_ALLOW_LLM_EXEC + ",\n"
                + "\n"
                + "  // Сколько итераций «ответ → [FETCH] → уточнение» разрешено на\n"
                + "  // одно сообщение пользователя. 0 — fetch отключён (даже если\n"
                + "  // allow_llm_fetch=true). Больше — дороже, но глубже анализ.\n"
                + "  \"max_fetch_iterations\": " + DEFAULT_MAX_FETCH_ITERATIONS + ",\n"
                + "\n"
                + "  // ============================================================\n"
                + "  //  Базы данных\n"
                + "  // ============================================================\n"
                + "  //\n"
                + "  // LLM может выполнять SQL через [FETCH] sql:<name> <query> или\n"
                + "  // native tool query_database.\n"
                + "  \"allow_llm_db\": " + DEFAULT_ALLOW_LLM_DB + ",\n"
                + "\n"
                + "  // LLM может выполнять INSERT/UPDATE/DELETE/DDL через sql:.\n"
                + "  // false (рекомендуется) — только SELECT/SHOW/DESCRIBE;\n"
                + "  // write-запросы будут отклонены с явной ошибкой.\n"
                + "  \"allow_llm_db_write\": " + DEFAULT_ALLOW_LLM_DB_WRITE + ",\n"
                + "\n"
                + "  // Именованные подключения к БД.\n"
                + "  //\n"
                + "  // Поля каждой записи:\n"
                + "  //   name     — уникальное имя (по нему ссылаются: sql:<name> ...)\n"
                + "  //   type     — oracle | postgresql | sqlite | \"\" (пусто = авто по URL)\n"
                + "  //   url      — JDBC URL\n"
                + "  //   user     — опционально\n"
                + "  //   password — опционально\n"
                + "  //\n"
                + "  // Альтернатива этому файлу — долговременная память (переживает\n"
                + "  // рестарт без правки config.json и ПЕРЕКРЫВАЕТ одноимённые записи):\n"
                + "  //   memory: remember <name> db_connection = jdbc:<url> user=... password=...\n"
                + "  //   db: to-memory <name>     — закрепить существующее подключение\n"
                + "  //\n"
                + "  // Пример:\n"
                + "  //   \"db_connections\": [\n"
                + "  //     {\n"
                + "  //       \"name\": \"prod\",\n"
                + "  //       \"type\": \"postgresql\",\n"
                + "  //       \"url\": \"jdbc:postgresql://db.local:5432/app\",\n"
                + "  //       \"user\": \"app\",\n"
                + "  //       \"password\": \"secret\"\n"
                + "  //     }\n"
                + "  //   ]\n"
                + "  \"db_connections\": [],\n"
                + "\n"
                + "  // ============================================================\n"
                + "  //  Файловое хранилище\n"
                + "  // ============================================================\n"
                + "  //\n"
                + "  // Максимальный суммарный объём in-memory FileRegistry (файлы,\n"
                + "  // загруженные через /anthropic/v1/files и через recall:file:…).\n"
                + "  // При превышении — HTTP 507; очистить можно через `file: delete <id>`.\n"
                + "  \"max_file_storage_mb\": " + DEFAULT_MAX_FILE_STORAGE_MB + ",\n"
                + "\n"
                + "  // Расширения файлов, которые read:/readdir:/show:/grep: и\n"
                + "  // inline-документы считают ТЕКСТОВЫМИ и передают в LLM как текст.\n"
                + "  // Остальные — как бинарь (передаётся только пометка об имени).\n"
                + "  // Добавьте \"*\" в список, чтобы разрешить все расширения.\n"
                + "  \"inline_extensions\": [\n"
                + "    " + exts + "\n"
                + "  ]\n"
                + "}\n";
    }

    private static AppConfig parseFile(Path path, boolean required) {
        try {
            String text = Files.readString(path, StandardCharsets.UTF_8);
            String clean = stripComments(text);
            JSONObject o = new JSONObject(clean);

            int port = o.optInt("port", DEFAULT_PORT);
            if (port <= 0 || port > 65535) {
                Log.warn(LogSubsystem.CONFIG, "некорректный порт " + port + " — берём " + DEFAULT_PORT);
                port = DEFAULT_PORT;
            }

            String ollamaUrl = o.optString("ollama_url", DEFAULT_OLLAMA_URL).trim();
            if (ollamaUrl.isEmpty()) ollamaUrl = DEFAULT_OLLAMA_URL;
            while (ollamaUrl.endsWith("/")) {
                ollamaUrl = ollamaUrl.substring(0, ollamaUrl.length() - 1);
            }

            String model = o.optString("model", DEFAULT_MODEL).trim();
            if (model.isEmpty()) model = DEFAULT_MODEL;

            List<String> apiKeys = new ArrayList<>();
            JSONArray arr = o.optJSONArray("api_keys");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    String k = arr.optString(i, "").trim();
                    if (!k.isEmpty()) apiKeys.add(k);
                }
            }

            Set<String> inlineExt = new LinkedHashSet<>();
            if (o.has("inline_extensions")) {
                JSONArray extArr = o.optJSONArray("inline_extensions");
                if (extArr != null) {
                    for (int i = 0; i < extArr.length(); i++) {
                        String e = extArr.optString(i, "").trim().toLowerCase(Locale.ROOT);
                        while (e.startsWith(".")) e = e.substring(1);
                        if (!e.isEmpty()) inlineExt.add(e);
                    }
                }
                Log.info(LogSubsystem.CONFIG, "inline_extensions: задано явно, " + inlineExt.size() + " шт.");
            } else {
                inlineExt.addAll(DEFAULT_INLINE_EXTENSIONS);
                Log.info(LogSubsystem.CONFIG, "inline_extensions: не задано — используются значения по умолчанию (" + inlineExt.size() + " шт.)");
            }

            boolean think = o.optBoolean("think", DEFAULT_THINK);
            boolean allowLlmFetch = o.optBoolean("allow_llm_fetch", DEFAULT_ALLOW_LLM_FETCH);
            boolean allowLlmExec = o.optBoolean("allow_llm_exec", DEFAULT_ALLOW_LLM_EXEC);

            int maxFetchIterations = o.optInt("max_fetch_iterations", DEFAULT_MAX_FETCH_ITERATIONS);
            if (maxFetchIterations < 0) {
                Log.warn(LogSubsystem.CONFIG, "некорректный max_fetch_iterations " + maxFetchIterations
                        + " — берём " + DEFAULT_MAX_FETCH_ITERATIONS);
                maxFetchIterations = DEFAULT_MAX_FETCH_ITERATIONS;
            }

            long maxStorageMb = o.optLong("max_file_storage_mb", DEFAULT_MAX_FILE_STORAGE_MB);
            if (maxStorageMb <= 0) {
                Log.warn(LogSubsystem.CONFIG, "некорректный max_file_storage_mb " + maxStorageMb + " — берём " + DEFAULT_MAX_FILE_STORAGE_MB);
                maxStorageMb = DEFAULT_MAX_FILE_STORAGE_MB;
            }
            long maxFileStorageBytes = maxStorageMb * 1024 * 1024;

            boolean allowLlmDb = o.optBoolean("allow_llm_db", DEFAULT_ALLOW_LLM_DB);
            boolean allowLlmDbWrite = o.optBoolean("allow_llm_db_write", DEFAULT_ALLOW_LLM_DB_WRITE);
            JSONArray dbConnections = o.optJSONArray("db_connections");
            if (dbConnections == null) dbConnections = new JSONArray();

            String embeddingModel = o.optString("embedding_model", DEFAULT_EMBEDDING_MODEL).trim();
            if (embeddingModel.isEmpty()) embeddingModel = DEFAULT_EMBEDDING_MODEL;

            String memoryDbPath = o.optString("memory_db_path", DEFAULT_MEMORY_DB_PATH).trim();
            if (memoryDbPath.isEmpty()) memoryDbPath = DEFAULT_MEMORY_DB_PATH;

            int memoryTopK = o.optInt("memory_top_k", DEFAULT_MEMORY_TOP_K);
            if (memoryTopK <= 0) memoryTopK = DEFAULT_MEMORY_TOP_K;

            double memoryMinScore = o.optDouble("memory_min_score", DEFAULT_MEMORY_MIN_SCORE);
            if (memoryMinScore < 0 || memoryMinScore > 1) memoryMinScore = DEFAULT_MEMORY_MIN_SCORE;

            boolean allowLlmMemory = o.optBoolean("allow_llm_memory", DEFAULT_ALLOW_LLM_MEMORY);
            boolean allowLlmMemoryWrite = o.optBoolean("allow_llm_memory_write", DEFAULT_ALLOW_LLM_MEMORY_WRITE);

            Log.info(LogSubsystem.CONFIG, "think: " + think + (o.has("think") ? " (явно)" : " (по умолчанию)"));
            Log.info(LogSubsystem.CONFIG, "allow_llm_fetch: " + allowLlmFetch
                    + (o.has("allow_llm_fetch") ? " (явно)" : " (по умолчанию)")
                    + ", allow_llm_exec: " + allowLlmExec
                    + (o.has("allow_llm_exec") ? " (явно)" : " (по умолчанию)")
                    + ", max_fetch_iterations: " + maxFetchIterations
                    + (o.has("max_fetch_iterations") ? " (явно)" : " (по умолчанию)"));
            Log.info(LogSubsystem.CONFIG, "allow_llm_db: " + allowLlmDb
                    + (o.has("allow_llm_db") ? " (явно)" : " (по умолчанию)")
                    + ", allow_llm_db_write: " + allowLlmDbWrite
                    + (o.has("allow_llm_db_write") ? " (явно)" : " (по умолчанию)")
                    + ", db_connections: " + dbConnections.length()
                    + (o.has("db_connections") ? " (явно)" : " (по умолчанию)"));
            Log.info(LogSubsystem.CONFIG, "embedding_model: " + embeddingModel
                    + (o.has("embedding_model") ? " (явно)" : " (по умолчанию)")
                    + ", memory_db_path: " + memoryDbPath
                    + (o.has("memory_db_path") ? " (явно)" : " (по умолчанию)")
                    + ", memory_top_k: " + memoryTopK
                    + ", memory_min_score: " + memoryMinScore
                    + ", allow_llm_memory: " + allowLlmMemory
                    + ", allow_llm_memory_write: " + allowLlmMemoryWrite);
            Log.info(LogSubsystem.CONFIG, "max_file_storage_mb: " + maxStorageMb + (o.has("max_file_storage_mb") ? " (явно)" : " (по умолчанию)"));
            Log.info(LogSubsystem.CONFIG, "loaded: " + path.toAbsolutePath());

            return new AppConfig(
                    port, ollamaUrl, model,
                    Collections.unmodifiableList(apiKeys),
                    Collections.unmodifiableSet(inlineExt),
                    think,
                    maxFileStorageBytes,
                    path.toAbsolutePath().toString(),
                    allowLlmFetch,
                    allowLlmExec,
                    maxFetchIterations,
                    allowLlmDb,
                    allowLlmDbWrite,
                    dbConnections,
                    embeddingModel,
                    memoryDbPath,
                    memoryTopK,
                    memoryMinScore,
                    allowLlmMemory,
                    allowLlmMemoryWrite);
        } catch (IOException | RuntimeException e) {
            if (required) {
                Log.error(LogSubsystem.CONFIG, "FATAL: не удалось прочитать " + path + ": " + e.getMessage());
                throw new RuntimeException("cannot load config: " + path, e);
            }
            Log.warn(LogSubsystem.CONFIG, path + " не прочитан (" + e.getMessage() + ") — используются встроенные значения");
            return defaults();
        }
    }

    static String stripComments(String text) {
        if (text == null || text.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(text.length());
        int n = text.length();
        int i = 0;
        while (i < n) {
            char c = text.charAt(i);
            if (c == '"') {
                sb.append(c);
                i++;
                while (i < n) {
                    char ch = text.charAt(i);
                    sb.append(ch);
                    i++;
                    if (ch == '\\' && i < n) {
                        sb.append(text.charAt(i));
                        i++;
                        continue;
                    }
                    if (ch == '"') break;
                }
                continue;
            }
            if (c == '/' && i + 1 < n) {
                char next = text.charAt(i + 1);
                if (next == '/') {
                    i += 2;
                    while (i < n && text.charAt(i) != '\n') i++;
                    if (i < n) { sb.append('\n'); i++; }
                    continue;
                }
                if (next == '*') {
                    i += 2;
                    while (i + 1 < n && !(text.charAt(i) == '*' && text.charAt(i + 1) == '/')) {
                        i++;
                    }
                    i = Math.min(i + 2, n);
                    sb.append(' ');
                    continue;
                }
            }
            sb.append(c);
            i++;
        }
        return sb.toString();
    }

    private static Path jarDir() {
        try {
            Path p = Paths.get(AppConfig.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            return Files.isDirectory(p) ? p : p.getParent();
        } catch (Exception e) {
            return Paths.get(".");
        }
    }

    @Override
    public String toString() {
        return "AppConfig{port=" + port
                + ", ollamaUrl='" + ollamaUrl + '\''
                + ", model='" + model + '\''
                + ", embeddingModel='" + embeddingModel + '\''
                + ", apiKeys=" + apiKeys.size()
                + ", inlineExtensions=" + inlineExtensions.size()
                + ", think=" + think
                + ", allowLlmFetch=" + allowLlmFetch
                + ", allowLlmExec=" + allowLlmExec
                + ", maxFetchIterations=" + maxFetchIterations
                + ", allowLlmDb=" + allowLlmDb
                + ", allowLlmDbWrite=" + allowLlmDbWrite
                + ", dbConnections=" + (dbConnections == null ? 0 : dbConnections.length())
                + ", memoryDbPath='" + memoryDbPath + '\''
                + ", memoryTopK=" + memoryTopK
                + ", memoryMinScore=" + memoryMinScore
                + ", allowLlmMemory=" + allowLlmMemory
                + ", allowLlmMemoryWrite=" + allowLlmMemoryWrite
                + ", maxFileStorageMb=" + (maxFileStorageBytes / 1024 / 1024)
                + ", source=" + (sourcePath == null ? "<defaults>" : sourcePath)
                + '}';
    }
}