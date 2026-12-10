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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class AppConfig {

    public static final int    DEFAULT_PORT       = 8082;
    public static final String DEFAULT_OLLAMA_URL = "http://192.168.131.221:11434";
    public static final String DEFAULT_MODEL      = "deepseek-r1:8b";

    public static final boolean DEFAULT_THINK     = true;
    public static final boolean DEFAULT_DEBUG     = false;
    public static final long DEFAULT_MAX_FILE_STORAGE_MB = 256L;

    public static final boolean DEFAULT_ALLOW_LLM_FETCH    = true;
    public static final boolean DEFAULT_ALLOW_LLM_EXEC     = true;
    public static final boolean DEFAULT_ALLOW_LLM_WRITE    = true;
    public static final int     DEFAULT_MAX_FETCH_ITERATIONS = 3;

    public static final boolean DEFAULT_ALLOW_LLM_DB        = true;
    public static final boolean DEFAULT_ALLOW_LLM_DB_WRITE  = false;

    public static final String  DEFAULT_EMBEDDING_MODEL    = "all-minilm:33m";
    public static final String  DEFAULT_MEMORY_DB_PATH     = "memory.sqlite";
    public static final int     DEFAULT_MEMORY_TOP_K       = 5;
    public static final double  DEFAULT_MEMORY_MIN_SCORE   = 0.35;
    public static final boolean DEFAULT_ALLOW_LLM_MEMORY   = true;
    public static final boolean DEFAULT_ALLOW_LLM_MEMORY_WRITE = true;

    // ===== Python execution (Jupyter-like session) =====
    public static final String  DEFAULT_PYTHON_EXECUTABLE  = "";
    public static final boolean DEFAULT_ALLOW_LLM_PYTHON   = true;
    public static final int     DEFAULT_PYTHON_SESSION_IDLE_TIMEOUT_SEC = 600;

    // ===== Govorilka (Text-to-Speech) =====
    public static final String  DEFAULT_GOVORILKA_DIR      = "Govorilka_cp";
    public static final String  DEFAULT_GOVORILKA_VOICE    = "irina";
    public static final int     DEFAULT_GOVORILKA_SPEED    = 90;
    public static final int     DEFAULT_GOVORILKA_TIMEOUT_SEC = 60;

    // ===== ASR (Vosk - Speech-to-Text) =====
    public static final String  DEFAULT_VOSK_MODEL_PATH    = "vosk-model";
    public static final int     DEFAULT_VOSK_SAMPLE_RATE   = 16000;
    public static final long    DEFAULT_VOSK_MAX_BODY_BYTES = 268_435_456L; // 256 MB

    public static final String  DEFAULT_WORKSPACE_DIR      = "workspace";

    public static final String  DEFAULT_SYSTEM_PROMPT =
            "You are a helpful, harmless, and honest AI assistant. "
                    + "Answer clearly and concisely. If you are unsure, say so. "
                    + "Follow the user instructions and formatting preferences.";

    public static final double  DEFAULT_TEMPERATURE        = 0.7;

    public static final Set<String> DEFAULT_INLINE_EXTENSIONS = Set.of(
            "java", "kt", "kts", "ts", "tsx", "js", "jsx", "mjs",
            "py", "py3", "rb", "go", "rs", "c", "cpp", "cxx", "cc", "h", "hpp", "hh",
            "cs", "php", "swift", "scala", "sh", "bash", "zsh",
            "txt", "md", "markdown", "csv", "tsv", "log", "smali",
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
    public final boolean      debug;
    public final long         maxFileStorageBytes;
    public final String       sourcePath;

    public final boolean      allowLlmFetch;
    public final boolean      allowLlmExec;
    public final boolean      allowLlmWrite;
    public final int          maxFetchIterations;

    public final boolean      allowLlmDb;
    public final boolean      allowLlmDbWrite;
    public final JSONArray    dbConnections;

    public final JSONArray    apiEndpoints;

    public final String       embeddingModel;
    public final String       memoryDbPath;
    public final int          memoryTopK;
    public final double       memoryMinScore;
    public final boolean      allowLlmMemory;
    public final boolean      allowLlmMemoryWrite;

    public final boolean      allowLlmPython;
    public final String       pythonExecutable;
    public final int          pythonSessionIdleTimeoutSec;

    public final String       govorilkaDir;
    public final String       govorilkaVoice;
    public final int          govorilkaSpeed;
    public final int          govorilkaTimeoutSec;

    // === ASR (Vosk) ===
    public final String       voskModelPath;
    public final int          voskSampleRate;
    public final long         voskMaxBodyBytes;

    public final String       systemPrompt;
    public final double       temperature;

    public volatile String    workspaceDir;
    public final JSONArray    namedDirectories;

    private AppConfig(int port, String ollamaUrl, String model,
                      List<String> apiKeys, Set<String> inlineExtensions,
                      boolean think, boolean debug, long maxFileStorageBytes, String sourcePath,
                      boolean allowLlmFetch, boolean allowLlmExec, boolean allowLlmWrite, int maxFetchIterations,
                      boolean allowLlmDb, boolean allowLlmDbWrite, JSONArray dbConnections,
                      JSONArray apiEndpoints,
                      String embeddingModel, String memoryDbPath, int memoryTopK,
                      double memoryMinScore, boolean allowLlmMemory, boolean allowLlmMemoryWrite,
                      boolean allowLlmPython, String pythonExecutable, int pythonSessionIdleTimeoutSec,
                      String govorilkaDir, String govorilkaVoice, int govorilkaSpeed, int govorilkaTimeoutSec,
                      String voskModelPath, int voskSampleRate, long voskMaxBodyBytes,
                      String workspaceDir, JSONArray namedDirectories,
                      String systemPrompt, double temperature) {
        this.port = port;
        this.ollamaUrl = ollamaUrl;
        this.model = model;
        this.apiKeys = apiKeys;
        this.inlineExtensions = inlineExtensions;
        this.think = think;
        this.debug = debug;
        this.maxFileStorageBytes = maxFileStorageBytes;
        this.sourcePath = sourcePath;
        this.allowLlmFetch = allowLlmFetch;
        this.allowLlmExec = allowLlmExec;
        this.allowLlmWrite = allowLlmWrite;
        this.maxFetchIterations = maxFetchIterations;
        this.allowLlmDb = allowLlmDb;
        this.allowLlmDbWrite = allowLlmDbWrite;
        this.dbConnections = dbConnections;
        this.apiEndpoints = apiEndpoints;
        this.embeddingModel = embeddingModel;
        this.memoryDbPath = memoryDbPath;
        this.memoryTopK = memoryTopK;
        this.memoryMinScore = memoryMinScore;
        this.allowLlmMemory = allowLlmMemory;
        this.allowLlmMemoryWrite = allowLlmMemoryWrite;
        this.allowLlmPython = allowLlmPython;
        this.pythonExecutable = pythonExecutable;
        this.pythonSessionIdleTimeoutSec = pythonSessionIdleTimeoutSec;
        this.govorilkaDir = govorilkaDir;
        this.govorilkaVoice = govorilkaVoice;
        this.govorilkaSpeed = govorilkaSpeed;
        this.govorilkaTimeoutSec = govorilkaTimeoutSec;
        this.voskModelPath = voskModelPath;
        this.voskSampleRate = voskSampleRate;
        this.voskMaxBodyBytes = voskMaxBodyBytes;
        this.workspaceDir = workspaceDir;
        this.namedDirectories = namedDirectories;
        this.systemPrompt = systemPrompt;
        this.temperature = temperature;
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
                DEFAULT_THINK, DEFAULT_DEBUG, DEFAULT_MAX_FILE_STORAGE_MB * 1024 * 1024, null,
                DEFAULT_ALLOW_LLM_FETCH, DEFAULT_ALLOW_LLM_EXEC, DEFAULT_ALLOW_LLM_WRITE, DEFAULT_MAX_FETCH_ITERATIONS,
                DEFAULT_ALLOW_LLM_DB, DEFAULT_ALLOW_LLM_DB_WRITE, new JSONArray(), new JSONArray(),
                DEFAULT_EMBEDDING_MODEL, DEFAULT_MEMORY_DB_PATH, DEFAULT_MEMORY_TOP_K, DEFAULT_MEMORY_MIN_SCORE,
                DEFAULT_ALLOW_LLM_MEMORY, DEFAULT_ALLOW_LLM_MEMORY_WRITE,
                DEFAULT_ALLOW_LLM_PYTHON, DEFAULT_PYTHON_EXECUTABLE, DEFAULT_PYTHON_SESSION_IDLE_TIMEOUT_SEC,
                DEFAULT_GOVORILKA_DIR, DEFAULT_GOVORILKA_VOICE, DEFAULT_GOVORILKA_SPEED, DEFAULT_GOVORILKA_TIMEOUT_SEC,
                DEFAULT_VOSK_MODEL_PATH, DEFAULT_VOSK_SAMPLE_RATE, DEFAULT_VOSK_MAX_BODY_BYTES,
                DEFAULT_WORKSPACE_DIR, new JSONArray(),
                DEFAULT_SYSTEM_PROMPT, DEFAULT_TEMPERATURE);
    }

    public static AppConfig load(String[] args) {
        Path explicit = explicitPath(args);
        if (explicit != null) return parseFile(explicit, true);

        Path jarConfig = jarDir().resolve("config.json");
        if (Files.isRegularFile(jarConfig)) return parseFile(jarConfig, false);

        Path cwdConfig = Paths.get("config.json");
        if (Files.isRegularFile(cwdConfig)) return parseFile(cwdConfig, false);

        return createAndLoadDefault();
    }

    public static void ensureWorkspace() {
        AppConfig cfg = current;
        if (cfg == null) return;

        Path wsPath = Paths.get(cfg.workspaceDir);
        if (!wsPath.isAbsolute()) {
            String userDir = System.getProperty("user.dir");
            wsPath = Paths.get(userDir).resolve(cfg.workspaceDir).normalize();
        }

        try {
            Files.createDirectories(wsPath);
        } catch (IOException e) {
            Log.error(LogSubsystem.CONFIG, "Не удалось создать рабочую директорию " + wsPath + ": " + e.getMessage());
            return;
        }

        String absPath = wsPath.toString().replace("\\", "\\\\");
        if (!absPath.equals(cfg.workspaceDir)) {
            cfg.workspaceDir = absPath;
            updateConfigFile("workspace_dir", absPath);
            Log.info(LogSubsystem.CONFIG, "workspace_dir обновлён на абсолютный путь: " + absPath);
        }
    }

    private static void updateConfigFile(String key, String value) {
        AppConfig cfg = current;
        if (cfg.sourcePath == null) return;
        Path path = Paths.get(cfg.sourcePath);
        if (!Files.exists(path)) return;

        try {
            String text = Files.readString(path, StandardCharsets.UTF_8);
            String jsonValue = value.replace("\\", "\\\\");
            String regex = "(\"" + key + "\"\\s*:\\s*\")[^\"]*(\")";
            Pattern p = Pattern.compile(regex);
            Matcher m = p.matcher(text);

            if (m.find()) {
                String newText = m.replaceFirst(m.group(1) + jsonValue + m.group(2));
                Files.writeString(path, newText, StandardCharsets.UTF_8);
            }
        } catch (Exception e) {
            Log.warn(LogSubsystem.CONFIG, "Не удалось обновить config.json: " + e.getMessage());
        }
    }

    private static AppConfig createAndLoadDefault() {
        Path target = chooseDefaultPath();
        Path abs = target.toAbsolutePath();
        try {
            Path parent = abs.getParent();
            if (parent != null) Files.createDirectories(parent);
            Files.writeString(target, defaultConfigContent(), StandardCharsets.UTF_8);
            Log.info(LogSubsystem.CONFIG, "файл не найден — создан по умолчанию: " + abs);
        } catch (IOException e) {
            Log.warn(LogSubsystem.CONFIG, "не удалось создать " + abs + ": " + e.getMessage());
            return defaults();
        }
        return parseFile(target, false);
    }

    private static Path explicitPath(String[] args) {
        String sysProp = System.getProperty("config");
        if (sysProp != null && !sysProp.isBlank()) return Paths.get(sysProp.trim());
        if (args != null) {
            for (String a : args) {
                if (a == null || a.isBlank() || a.startsWith("-")) continue;
                return Paths.get(a);
            }
        }
        return null;
    }

    private static Path chooseDefaultPath() {
        Path jar = jarDir();
        String name = jar.getFileName() == null ? "" : jar.getFileName().toString();
        if ("classes".equals(name) || "test-classes".equals(name)) return Paths.get("config.json");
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
                + "  // Выводить в консоль полные JSON-запросы от клиента и в LLM.\n"
                + "  // По умолчанию false (отключено), чтобы не засорять консоль.\n"
                + "  \"debug\": " + DEFAULT_DEBUG + ",\n"
                + "\n"
                + "  // ============================================================\n"
                + "  //  LLM: системный промпт и температура\n"
                + "  // ============================================================\n"
                + "  //\n"
                + "  // Системный промпт по умолчанию. Клиент загружает его в настройки\n"
                + "  // (браузер, localStorage) при первом запуске. Пользователь может\n"
                + "  // изменить его в интерфейсе. Итоговый запрос к LLM содержит этот\n"
                + "  // текст плюс служебные блоки (tool mode / fetch protocol).\n"
                + "  \"system_prompt\": \"" + DEFAULT_SYSTEM_PROMPT + "\",\n"
                + "\n"
                + "  // Температура генерации (0.0 – 2.0). Клиент загружает её в настройки\n"
                + "  // и отправляет обратно в каждом запросе. Меньше — стабильнее ответы,\n"
                + "  // больше — разнообразнее. По умолчанию 0.7.\n"
                + "  \"temperature\": " + DEFAULT_TEMPERATURE + ",\n"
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
                + "  // каталога запуска прокси. Здесь хранятся notes, command-шаблоны,\n"
                + "  // подключения к БД (category=\"db_connection\"), именованные\n"
                + "  // каталоги (category=\"named_directory\") и API-endpoint'ы\n"
                + "  // (category=\"api_endpoint\").\n"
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
                + "  // LLM может создавать и удалять файлы через [FETCH] write: и delete:.\n"
                + "  // Файлы создаются в workspace_dir (см. ниже) или в именованных каталогах (@name/).\n"
                + "  \"allow_llm_write\": " + DEFAULT_ALLOW_LLM_WRITE + ",\n"
                + "\n"
                + "  // Сколько итераций «ответ → [FETCH] → уточнение» разрешено на\n"
                + "  // одно сообщение пользователя. 0 — fetch отключён (даже если\n"
                + "  // allow_llm_fetch=true). Больше — дороже, но глубже анализ.\n"
                + "  \"max_fetch_iterations\": " + DEFAULT_MAX_FETCH_ITERATIONS + ",\n"
                + "\n"
                + "  // ============================================================\n"
                + "  //  Python (Jupyter-подобная сессия)\n"
                + "  // ============================================================\n"
                + "  //\n"
                + "  // LLM может выполнять Python-код в постоянной сессии через\n"
                + "  // [FETCH] python:<code> или native tool execute_python.\n"
                + "  // Пользователь использует тот же синтаксис в чате (python: <code>).\n"
                + "  // Сессия сохраняет состояние между вызовами (imports, переменные).\n"
                + "  // false — python: не попадает в промпт модели, директивы отклоняются.\n"
                + "  \"allow_llm_python\": " + DEFAULT_ALLOW_LLM_PYTHON + ",\n"
                + "\n"
                + "  // Имя/путь к интерпретатору Python. Пустая строка — автодетект:\n"
                + "  // на Linux — python3 → python; на Windows — py → python → python3.\n"
                + "  // Пример: \"python3\", \"/usr/bin/python3\", \"C:\\\\Python311\\\\python.exe\"\n"
                + "  \"python_executable\": \"" + DEFAULT_PYTHON_EXECUTABLE + "\",\n"
                + "\n"
                + "  // Через сколько секунд простоя неактивная Python-сессия будет\n"
                + "  // автоматически убита. 0 — не убивать никогда (сессия живёт\n"
                + "  // до рестарта прокси или до `python:stop`).\n"
                + "  \"python_session_idle_timeout_sec\": " + DEFAULT_PYTHON_SESSION_IDLE_TIMEOUT_SEC + ",\n"
                + "\n"
                + "  // ============================================================\n"
                + "  //  Озвучивание текста (Govorilka_cp - только для Windows)\n"
                + "  // ============================================================\n"
                + "  //\n"
                + "  // Каталог с утилитой Govorilka_cp.exe (относительно исполняемого файла).\n"
                + "  // Оставьте пустым, чтобы использовать каталог по умолчанию рядом с jar.\n"
                + "  \"govorilka_dir\": \"" + DEFAULT_GOVORILKA_DIR + "\",\n"
                + "\n"
                + "  // Голос по умолчанию (например: irina, yuri, ...)\n"
                + "  \"govorilka_voice\": \"" + DEFAULT_GOVORILKA_VOICE + "\",\n"
                + "\n"
                + "  // Скорость речи по умолчанию (обычно 60-120)\n"
                + "  \"govorilka_speed\": " + DEFAULT_GOVORILKA_SPEED + ",\n"
                + "\n"
                + "  // Таймаут выполнения процесса озвучивания в секундах\n"
                + "  \"govorilka_timeout_sec\": " + DEFAULT_GOVORILKA_TIMEOUT_SEC + ",\n"
                + "\n"
                + "  // ============================================================\n"
                + "  //  Распознавание речи (ASR: Vosk)\n"
                + "  // ============================================================\n"
                + "  //\n"
                + "  // Путь к каталогу с моделью Vosk.\n"
                + "  // Можно указать абсолютный путь или относительный (относительно рабочей директории).\n"
                + "  // Пример: \"C:\\\\JavaProject\\\\VoskApiService_git\\\\vosk-model\\\\vosk-model-small-ru-0.22\"\n"
                + "  \"vosk_model_path\": \"" + DEFAULT_VOSK_MODEL_PATH + "\",\n"
                + "\n"
                + "  // Частота дискретизации аудио (Гц). Должна соответствовать модели Vosk.\n"
                + "  \"vosk_sample_rate\": " + DEFAULT_VOSK_SAMPLE_RATE + ",\n"
                + "\n"
                + "  // Максимальный размер тела запроса для ASR (в байтах).\n"
                + "  // 256 МБ по умолчанию.\n"
                + "  \"vosk_max_body_bytes\": " + DEFAULT_VOSK_MAX_BODY_BYTES + ",\n"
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
                + "  //  API-Endpoint'ы (переключение LLM-провайдеров)\n"
                + "  // ============================================================\n"
                + "  //\n"
                + "  // Именованные точки подключения к API LLM-провайдеров\n"
                + "  // (Ollama, OpenAI-совместимые сервисы, Anthropic и т.п.).\n"
                + "  //\n"
                + "  // Поля каждой записи:\n"
                + "  //   name    — уникальное имя (для `model:use <name> <model>`\n"
                + "  //             и id вида \"<name>/<model>\" в model:list);\n"
                + "  //   url     — базовый URL без завершающего слэша\n"
                + "  //             (например http://127.0.0.1:11434 или https://api.example.com);\n"
                + "  //   api_key — API-ключ (пустая строка = локальный endpoint без ключа).\n"
                + "  //\n"
                + "  // Дополнительно такие точки можно создавать/удалять в runtime:\n"
                + "  //   model:add <name> <url> [api_key=<key>]      — добавить\n"
                + "  //   model:remove <name>                        — удалить\n"
                + "  //   model:endpoints                            — список\n"
                + "  //   model:use <name> <model>                   — переключить активную модель\n"
                + "  //   model:list                                 — все модели со всех endpoint'ов\n"
                + "  //\n"
                + "  // ВАЖНО: точка подключения, добавленная через `model:add`, сохраняется\n"
                + "  // в долговременной памяти (category=\"api_endpoint\") и переживает рестарт.\n"
                + "  // Точки из этого массива (source=\"config\") перекрываются\n"
                + "  // одноимёнными из долговременной памяти.\n"
                + "  //\n"
                + "  // Пример:\n"
                + "  //   \"api_endpoints\": [\n"
                + "  //     { \"name\": \"local\",  \"url\": \"http://127.0.0.1:11434\", \"api_key\": \"\" },\n"
                + "  //     { \"name\": \"openai\", \"url\": \"https://api.openai.com\",    \"api_key\": \"sk-...\" }\n"
                + "  //   ]\n"
                + "  \"api_endpoints\": [],\n"
                + "\n"
                + "  // ============================================================\n"
                + "  //  Файловое хранилище и Рабочая директория (Workspace)\n"
                + "  // ============================================================\n"
                + "  //\n"
                + "  // Максимальный суммарный объём in-memory FileRegistry (файлы,\n"
                + "  // загруженные через /anthropic/v1/files и через recall:file:…).\n"
                + "  // При превышении — HTTP 507; очистить можно через `file: delete <id>`.\n"
                + "  \"max_file_storage_mb\": " + DEFAULT_MAX_FILE_STORAGE_MB + ",\n"
                + "\n"
                + "  // Базовая директория для создания файлов. Если LLM или пользователь\n"
                + "  // указывают относительный путь (например, `write:src/App.java`),\n"
                + "  // файл будет создан здесь. Если директория не существует, она будет создана.\n"
                + "  // Изменить на лету: `workspace: <path>`\n"
                + "  \"workspace_dir\": \"" + DEFAULT_WORKSPACE_DIR + "\",\n"
                + "\n"
                + "  // Именованные каталоги для конкретных назначений.\n"
                + "  // Позволяют LLM и пользователю безопасно писать в конкретные места,\n"
                + "  // используя псевдонимы. Например, `write:@web/index.html` создаст\n"
                + "  // файл в каталоге `C:\\AppServ\\www\\index.html`.\n"
                + "  //\n"
                + "  // Пример:\n"
                + "  //   \"named_directories\": [\n"
                + "  //     { \"name\": \"web\", \"path\": \"C:\\\\AppServ\\\\www\" },\n"
                + "  //     { \"name\": \"temp\", \"path\": \"C:\\\\Temp\" }\n"
                + "  //   ]\n"
                + "  \"named_directories\": [],\n"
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
            JSONObject o = new JSONObject(stripComments(text));

            int port = o.optInt("port", DEFAULT_PORT);
            if (port <= 0 || port > 65535) port = DEFAULT_PORT;

            String ollamaUrl = o.optString("ollama_url", DEFAULT_OLLAMA_URL).trim();
            if (ollamaUrl.isEmpty()) ollamaUrl = DEFAULT_OLLAMA_URL;
            while (ollamaUrl.endsWith("/")) ollamaUrl = ollamaUrl.substring(0, ollamaUrl.length() - 1);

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
            } else {
                inlineExt.addAll(DEFAULT_INLINE_EXTENSIONS);
            }

            boolean think = o.optBoolean("think", DEFAULT_THINK);
            boolean debug = o.optBoolean("debug", DEFAULT_DEBUG);
            boolean allowLlmFetch = o.optBoolean("allow_llm_fetch", DEFAULT_ALLOW_LLM_FETCH);
            boolean allowLlmExec = o.optBoolean("allow_llm_exec", DEFAULT_ALLOW_LLM_EXEC);
            boolean allowLlmWrite = o.optBoolean("allow_llm_write", DEFAULT_ALLOW_LLM_WRITE);
            int maxFetchIterations = o.optInt("max_fetch_iterations", DEFAULT_MAX_FETCH_ITERATIONS);
            if (maxFetchIterations < 0) maxFetchIterations = DEFAULT_MAX_FETCH_ITERATIONS;

            long maxStorageMb = o.optLong("max_file_storage_mb", DEFAULT_MAX_FILE_STORAGE_MB);
            if (maxStorageMb <= 0) maxStorageMb = DEFAULT_MAX_FILE_STORAGE_MB;

            boolean allowLlmDb = o.optBoolean("allow_llm_db", DEFAULT_ALLOW_LLM_DB);
            boolean allowLlmDbWrite = o.optBoolean("allow_llm_db_write", DEFAULT_ALLOW_LLM_DB_WRITE);
            JSONArray dbConnections = o.optJSONArray("db_connections");
            if (dbConnections == null) dbConnections = new JSONArray();

            JSONArray apiEndpoints = o.optJSONArray("api_endpoints");
            if (apiEndpoints == null) apiEndpoints = new JSONArray();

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

            boolean allowLlmPython = o.optBoolean("allow_llm_python", DEFAULT_ALLOW_LLM_PYTHON);
            String pythonExecutable = o.optString("python_executable", DEFAULT_PYTHON_EXECUTABLE).trim();
            int pythonSessionIdleTimeoutSec = o.optInt("python_session_idle_timeout_sec", DEFAULT_PYTHON_SESSION_IDLE_TIMEOUT_SEC);
            if (pythonSessionIdleTimeoutSec < 0) {
                pythonSessionIdleTimeoutSec = DEFAULT_PYTHON_SESSION_IDLE_TIMEOUT_SEC;
            }

            String govorilkaDir = o.optString("govorilka_dir", DEFAULT_GOVORILKA_DIR).trim();
            if (govorilkaDir.isEmpty()) govorilkaDir = DEFAULT_GOVORILKA_DIR;
            String govorilkaVoice = o.optString("govorilka_voice", DEFAULT_GOVORILKA_VOICE).trim();
            if (govorilkaVoice.isEmpty()) govorilkaVoice = DEFAULT_GOVORILKA_VOICE;
            int govorilkaSpeed = o.optInt("govorilka_speed", DEFAULT_GOVORILKA_SPEED);
            int govorilkaTimeoutSec = o.optInt("govorilka_timeout_sec", DEFAULT_GOVORILKA_TIMEOUT_SEC);

            String voskModelPath = o.optString("vosk_model_path", DEFAULT_VOSK_MODEL_PATH).trim();
            if (voskModelPath.isEmpty()) voskModelPath = DEFAULT_VOSK_MODEL_PATH;
            int voskSampleRate = o.optInt("vosk_sample_rate", DEFAULT_VOSK_SAMPLE_RATE);
            if (voskSampleRate <= 0) voskSampleRate = DEFAULT_VOSK_SAMPLE_RATE;
            long voskMaxBodyBytes = o.optLong("vosk_max_body_bytes", DEFAULT_VOSK_MAX_BODY_BYTES);
            if (voskMaxBodyBytes <= 0) voskMaxBodyBytes = DEFAULT_VOSK_MAX_BODY_BYTES;

            String workspaceDir = o.optString("workspace_dir", DEFAULT_WORKSPACE_DIR).trim();
            if (workspaceDir.isEmpty()) workspaceDir = DEFAULT_WORKSPACE_DIR;

            JSONArray namedDirectories = o.optJSONArray("named_directories");
            if (namedDirectories == null) namedDirectories = new JSONArray();

            String systemPrompt = o.optString("system_prompt", DEFAULT_SYSTEM_PROMPT).trim();
            if (systemPrompt.isEmpty()) systemPrompt = DEFAULT_SYSTEM_PROMPT;

            double temperature = o.optDouble("temperature", DEFAULT_TEMPERATURE);
            if (Double.isNaN(temperature) || temperature < 0.0 || temperature > 2.0) {
                temperature = DEFAULT_TEMPERATURE;
            }

            Log.info(LogSubsystem.CONFIG, "loaded: " + path.toAbsolutePath());

            return new AppConfig(
                    port, ollamaUrl, model,
                    Collections.unmodifiableList(apiKeys),
                    Collections.unmodifiableSet(inlineExt),
                    think, debug,
                    maxStorageMb * 1024 * 1024,
                    path.toAbsolutePath().toString(),
                    allowLlmFetch, allowLlmExec, allowLlmWrite, maxFetchIterations,
                    allowLlmDb, allowLlmDbWrite, dbConnections,
                    apiEndpoints,
                    embeddingModel, memoryDbPath, memoryTopK, memoryMinScore,
                    allowLlmMemory, allowLlmMemoryWrite,
                    allowLlmPython, pythonExecutable, pythonSessionIdleTimeoutSec,
                    govorilkaDir, govorilkaVoice, govorilkaSpeed, govorilkaTimeoutSec,
                    voskModelPath, voskSampleRate, voskMaxBodyBytes,
                    workspaceDir, namedDirectories,
                    systemPrompt, temperature);
        } catch (IOException | RuntimeException e) {
            if (required) throw new RuntimeException("cannot load config: " + path, e);
            return defaults();
        }
    }

    static String stripComments(String text) {
        if (text == null || text.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(text.length());
        int n = text.length(), i = 0;
        while (i < n) {
            char c = text.charAt(i);
            if (c == '"') {
                sb.append(c); i++;
                while (i < n) {
                    char ch = text.charAt(i);
                    sb.append(ch); i++;
                    if (ch == '\\' && i < n) { sb.append(text.charAt(i)); i++; continue; }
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
                    while (i + 1 < n && !(text.charAt(i) == '*' && text.charAt(i + 1) == '/')) i++;
                    i = Math.min(i + 2, n);
                    sb.append(' ');
                    continue;
                }
            }
            sb.append(c); i++;
        }
        return sb.toString();
    }

    private static Path jarDir() {
        try {
            Path p = Paths.get(AppConfig.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            return Files.isDirectory(p) ? p : p.getParent();
        } catch (Exception e) { return Paths.get("."); }
    }

    @Override
    public String toString() {
        return "AppConfig{port=" + port + ", model='" + model + "', allowLlmWrite=" + allowLlmWrite
                + ", allowLlmPython=" + allowLlmPython
                + ", pythonExecutable='" + (pythonExecutable.isEmpty() ? "<auto>" : pythonExecutable) + "'"
                + ", govorilkaDir='" + govorilkaDir + "', govorilkaVoice='" + govorilkaVoice + "', govorilkaSpeed=" + govorilkaSpeed + "'"
                + ", voskModelPath='" + voskModelPath + "', voskSampleRate=" + voskSampleRate
                + ", workspaceDir='" + workspaceDir + "', namedDirectories=" + namedDirectories.length()
                + ", apiEndpoints=" + apiEndpoints.length()
                + ", temperature=" + temperature
                + ", debug=" + debug
                + ", systemPrompt.length=" + (systemPrompt == null ? 0 : systemPrompt.length()) + "}";
    }
}