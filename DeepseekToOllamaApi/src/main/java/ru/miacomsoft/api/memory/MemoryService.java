package ru.miacomsoft.api.memory;

import org.json.JSONArray;
import ru.miacomsoft.api.core.OllamaClient;
import ru.miacomsoft.api.core.RuntimeState;
import ru.miacomsoft.api.db.DbConnectionInfo;
import ru.miacomsoft.api.db.DbRegistry;
import ru.miacomsoft.api.utils.AppConfig;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Фасад над MemoryStore + вычисление embeddings через OllamaClient.
 *
 * Все публичные методы потокобезопасны (внутри synchronized-блоки).
 * Инициализируется один раз из Main: MemoryService.init().
 *
 * Дополнительно: запись с category="db_connection" автоматически
 * регистрируется в DbRegistry под именем key. Формат value:
 *
 *   jdbc:<url> [user=<u>] [password=<p>] [type=<oracle|postgresql|sqlite>] [driver=<fqcn>]
 *
 * Пример:
 *   memory: remember prod-db db_connection = jdbc:postgresql://db.local:5432/app user=app password=secret
 *
 * После этого LLM может использовать подключение как обычно:
 *   query_database {connection:"prod-db", sql:"SELECT ..."}
 *   [FETCH] sql:prod-db SELECT ...
 *
 * При старте прокси вызывает rehydrateDbConnections(): все записи
 * category="db_connection" переносятся в DbRegistry (source="memory"),
 * перекрывая одноимённые из config.json. Благодаря этому пользователь
 * может держать подключения ИСКЛЮЧИТЕЛЬНО в долговременной памяти —
 * они переживают рестарт процесса.
 *
 * При forget/clear подключения, пришедшие из памяти, снимаются с регистрации.
 */
public final class MemoryService {

    private static volatile String embeddingModel;
    private static volatile MemoryStore store;
    private static volatile String initError = null;
    private static volatile boolean initialized = false;

    private MemoryService() {}

    public static synchronized void init() {
        if (initialized) return;
        initialized = true;
        AppConfig cfg = AppConfig.current();

        embeddingModel = (cfg.embeddingModel == null || cfg.embeddingModel.isBlank())
                ? AppConfig.DEFAULT_EMBEDDING_MODEL
                : cfg.embeddingModel.trim();

        String pathStr = (cfg.memoryDbPath == null || cfg.memoryDbPath.isBlank())
                ? AppConfig.DEFAULT_MEMORY_DB_PATH
                : cfg.memoryDbPath.trim();

        try {
            Path p = Paths.get(pathStr);
            store = new MemoryStore(p);
            Log.info(LogSubsystem.RUNTIME, "MemoryService ready: db=" + p.toAbsolutePath()
                    + ", embedding_model=" + embeddingModel);
        } catch (IOException e) {
            initError = e.getMessage();
            Log.error(LogSubsystem.RUNTIME, "MemoryService disabled: " + initError);
        }
    }

    public static boolean enabled() {
        return store != null;
    }

    public static String initError() {
        return initError;
    }

    public static String getEmbeddingModel() {
        return embeddingModel;
    }

    public static void setEmbeddingModel(String name) {
        if (name == null || name.isBlank()) return;
        embeddingModel = name.trim();
        Log.info(LogSubsystem.RUNTIME, "Embedding model changed to: " + embeddingModel);
    }

    // ============================================================
    //  Запись / чтение
    // ============================================================

    public static final class Result {
        public final boolean ok;
        public final String message;
        public final MemoryEntry entry;
        public final boolean dbRegistered;

        private Result(boolean ok, String message, MemoryEntry entry, boolean dbRegistered) {
            this.ok = ok;
            this.message = message;
            this.entry = entry;
            this.dbRegistered = dbRegistered;
        }
        static Result ok(MemoryEntry e, boolean db) { return new Result(true, null, e, db); }
        static Result fail(String msg)              { return new Result(false, msg, null, false); }
    }

    public static synchronized Result remember(String key, String value, String category, String metadata) {
        if (!enabled()) return Result.fail("memory disabled: " + initError);
        if (key == null || key.isBlank()) return Result.fail("key is required");
        if (value == null || value.isBlank()) return Result.fail("value is required");

        float[] emb = null;
        String embModel = null;
        if (embeddingModel != null && !embeddingModel.isBlank()) {
            try {
                JSONArray arr = OllamaClient.embed(embeddingModel, key + "\n" + value);
                emb = new float[arr.length()];
                for (int i = 0; i < emb.length; i++) emb[i] = (float) arr.getDouble(i);
                embModel = embeddingModel;
            } catch (Exception e) {
                Log.warn(LogSubsystem.RUNTIME, "embedding failed for key='"
                        + key + "': " + e.getMessage() + " — saving without vector");
            }
        }

        try {
            MemoryEntry e = new MemoryEntry(key, value, category, metadata,
                    emb, embModel, 0L, 0L);
            store.put(e);
            MemoryEntry saved = store.get(key);
            Log.info(LogSubsystem.RUNTIME, "memory remember: key='" + key
                    + "' category='" + e.category
                    + "' embedding=" + (emb == null ? "none" : emb.length + "d"));

            boolean dbRegistered = false;
            if ("db_connection".equalsIgnoreCase(e.category)) {
                dbRegistered = autoRegisterDbConnection(key, value, "memory");
            }

            return Result.ok(saved, dbRegistered);
        } catch (SQLException ex) {
            return Result.fail("store failed: " + ex.getMessage());
        }
    }

    public static synchronized MemoryEntry recallByKey(String key) {
        if (!enabled() || key == null) return null;
        return store.get(key.trim());
    }

    public static synchronized List<MemoryEntry> search(String query) {
        if (!enabled() || query == null || query.isBlank()) return List.of();
        AppConfig cfg = AppConfig.current();
        int topK = cfg.memoryTopK > 0 ? cfg.memoryTopK : 5;
        double minScore = cfg.memoryMinScore;

        if (embeddingModel == null || embeddingModel.isBlank()) {
            Log.warn(LogSubsystem.RUNTIME, "memory search: embedding model not set");
            return List.of();
        }

        try {
            JSONArray arr = OllamaClient.embed(embeddingModel, query);
            float[] vec = new float[arr.length()];
            for (int i = 0; i < vec.length; i++) vec[i] = (float) arr.getDouble(i);
            return store.searchSimilar(vec, embeddingModel, topK, minScore);
        } catch (Exception e) {
            Log.warn(LogSubsystem.RUNTIME, "memory search failed: " + e.getMessage());
            return List.of();
        }
    }

    public static synchronized boolean forget(String key) {
        if (!enabled() || key == null) return false;

        MemoryEntry e = store.get(key.trim());
        boolean ok = store.delete(key.trim());

        if (ok && e != null && "db_connection".equalsIgnoreCase(e.category)) {
            DbConnectionInfo reg = DbRegistry.get(e.key);
            // Удаляем из реестра только если оно пришло из памяти —
            // иначе можно случайно снести config-запись, когда пользователь
            // просто забыл memory-дубликат.
            if (reg != null && "memory".equals(reg.source)) {
                DbRegistry.remove(e.key);
                Log.info(LogSubsystem.RUNTIME,
                        "auto-unregistered db connection: name='" + e.key + "' (source=memory)");
            }
        }
        return ok;
    }

    public static synchronized int clear() {
        if (!enabled()) return 0;

        List<MemoryEntry> all = store.listAll();
        int autoUnregistered = 0;
        for (MemoryEntry e : all) {
            if ("db_connection".equalsIgnoreCase(e.category)) {
                DbConnectionInfo reg = DbRegistry.get(e.key);
                if (reg != null && "memory".equals(reg.source) && DbRegistry.remove(e.key) != null) {
                    autoUnregistered++;
                }
            }
        }
        int n = store.deleteAll();
        if (autoUnregistered > 0) {
            Log.info(LogSubsystem.RUNTIME, "memory cleared: " + n + " entries removed, "
                    + autoUnregistered + " db connections auto-unregistered");
        }
        return n;
    }

    public static synchronized List<MemoryEntry> listAll() {
        if (!enabled()) return List.of();
        return store.listAll();
    }

    public static synchronized List<MemoryEntry> listByCategory(String category) {
        if (!enabled()) return List.of();
        return store.listByCategory(category);
    }

    public static synchronized int count() {
        if (!enabled()) return 0;
        return store.count();
    }

    // ============================================================
    //  Восстановление db_connections из памяти при старте
    // ============================================================

    /**
     * Проходит по всем записям category="db_connection" в SQLite и регистрирует
     * их в DbRegistry с source="memory". Перекрывает одноимённые из config.json
     * (source="config") — так пользователь может «переопределить» конфиг из памяти.
     *
     * Вызывается из Main ПОСЛЕ DbRegistry.loadFromJson(cfg.dbConnections)
     * и MemoryService.init().
     *
     * @return количество успешно восстановленных подключений.
     */
    public static synchronized int rehydrateDbConnections() {
        if (!enabled()) {
            Log.info(LogSubsystem.RUNTIME,
                    "rehydrateDbConnections: memory disabled — skipped");
            return 0;
        }
        List<MemoryEntry> entries = store.listByCategory("db_connection");
        if (entries.isEmpty()) {
            Log.info(LogSubsystem.RUNTIME,
                    "rehydrateDbConnections: no db_connection entries in memory");
            return 0;
        }

        int ok = 0;
        int failed = 0;
        for (MemoryEntry e : entries) {
            boolean registered = autoRegisterDbConnection(e.key, e.value, "memory");
            if (registered) ok++;
            else failed++;
        }
        Log.info(LogSubsystem.RUNTIME, "rehydrateDbConnections: registered=" + ok
                + (failed > 0 ? ", failed=" + failed : "")
                + ", total in registry: " + DbRegistry.summaryWithSources());
        return ok;
    }

    // ============================================================
    //  Форматирование блоков для контекста LLM
    // ============================================================

    public static String buildMemoryBlock(List<MemoryEntry> entries, String queryDescription) {
        if (entries == null || entries.isEmpty()) {
            return "=== MEMORY START ===\n"
                    + "source: long-term-memory\n"
                    + "entries: 0\n"
                    + "query: " + nullSafe(queryDescription) + "\n"
                    + "(no matching entries)\n"
                    + "=== MEMORY END ===\n";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("=== MEMORY START ===\n");
        sb.append("source: long-term-memory\n");
        sb.append("fetched_at: ").append(java.time.Instant.now()).append("\n");
        sb.append("entries: ").append(entries.size()).append("\n");
        sb.append("query: ").append(nullSafe(queryDescription)).append("\n");
        for (MemoryEntry e : entries) {
            sb.append("--- [key=").append(e.key).append("]")
                    .append(" category=").append(e.category)
                    .append(" updated=").append(java.time.Instant.ofEpochMilli(e.updatedAt))
                    .append(" ---\n");
            sb.append(e.value);
            if (!e.value.endsWith("\n")) sb.append("\n");
            if (e.metadata != null && !e.metadata.isBlank()) {
                sb.append("metadata: ").append(e.metadata).append("\n");
            }
        }
        sb.append("=== MEMORY END ===\n");
        return sb.toString();
    }

    private static String nullSafe(String s) {
        return s == null ? "" : s;
    }

    // ============================================================
    //  Авто-регистрация db_connection в DbRegistry
    // ============================================================

    /**
     * Формат value: {@code jdbc:<url> [user=<u>] [password=<p>] [type=<t>] [driver=<d>]}.
     * Если url не начинается с jdbc:, ищем токен jdbc: где-то в value.
     * type/effectiveType определяются по URL, если не указано.
     *
     * @param source "memory" при вызове из remember()/rehydrate(), иное — не используется.
     * @return true, если подключение было успешно зарегистрировано.
     */
    private static boolean autoRegisterDbConnection(String key, String value, String source) {
        if (key == null || key.isBlank() || value == null || value.isBlank()) return false;

        List<String> tokens = tokenize(value);
        if (tokens.isEmpty()) {
            Log.warn(LogSubsystem.RUNTIME,
                    "auto-register db_connection skipped: empty value for key='" + key + "'");
            return false;
        }

        String url = null;
        for (String t : tokens) {
            String lower = t.toLowerCase(Locale.ROOT);
            // Ищем либо jdbc:, либо любой URI-формат (scheme://)
            if (lower.startsWith("jdbc:") || lower.contains("://")) {
                url = t;
                break;
            }
        }
        if (url == null) {
            Log.warn(LogSubsystem.RUNTIME,
                    "auto-register db_connection skipped: no 'jdbc:' or 'scheme://' URL found for key='"
                            + key + "' value=" + truncate(value, 200));
            return false;
        }

        String type = "";
        String user = "";
        String password = "";
        String driver = "";

        for (String t : tokens) {
            if (t.equals(url)) continue;
            int eq = t.indexOf('=');
            if (eq <= 0) continue;
            String k = t.substring(0, eq).toLowerCase(Locale.ROOT);
            String v = t.substring(eq + 1);
            switch (k) {
                case "user", "username" -> user = v;
                case "password", "pass", "pwd" -> password = v;
                case "type" -> type = v;
                case "driver" -> driver = v;
                default -> { /* игнорируем неизвестные поля */ }
            }
        }

        // Конструктор DbConnectionInfo сам распарсит URI и достанет user/pass, если они были в URL
        DbConnectionInfo info = new DbConnectionInfo(
                key, type, url, user, password,
                source == null ? "memory" : source);

        if (!info.isValid()) {
            Log.warn(LogSubsystem.RUNTIME,
                    "auto-register db_connection skipped: invalid info for key='" + key + "'");
            return false;
        }

        boolean existed = DbRegistry.get(key) != null;
        DbRegistry.put(info);

        Log.info(LogSubsystem.RUNTIME, "auto-registered db connection from memory: name='"
                + key + "' type=" + info.effectiveType() + " url=" + info.url
                + (info.user.isEmpty() ? "" : " user=" + info.user)
                + (info.password.isEmpty() ? "" : " password=<set>")
                + (existed ? " (updated)" : ""));
        return true;
    }

    /** Простая токенизация по пробелам с поддержкой двойных кавычек. */
    private static List<String> tokenize(String s) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inQuote = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"') { inQuote = !inQuote; continue; }
            if (!inQuote && Character.isWhitespace(c)) {
                if (cur.length() > 0) { out.add(cur.toString()); cur.setLength(0); }
            } else {
                cur.append(c);
            }
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out;
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        String one = s.replaceAll("\\s+", " ").trim();
        return one.length() > max ? one.substring(0, max) + "…" : one;
    }
}