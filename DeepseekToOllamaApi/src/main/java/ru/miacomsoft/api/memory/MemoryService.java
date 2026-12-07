package ru.miacomsoft.api.memory;

import org.json.JSONArray;
import ru.miacomsoft.api.core.ApiEndpointInfo;
import ru.miacomsoft.api.core.ApiEndpointRegistry;
import ru.miacomsoft.api.core.DirectoryInfo;
import ru.miacomsoft.api.core.DirectoryRegistry;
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
            boolean dirRegistered = false;
            boolean apiRegistered = false;

            if ("db_connection".equalsIgnoreCase(e.category)) {
                dbRegistered = autoRegisterDbConnection(key, value, "memory");
            } else if ("named_directory".equalsIgnoreCase(e.category)) {
                dirRegistered = autoRegisterNamedDirectory(key, value, "memory");
            } else if ("api_endpoint".equalsIgnoreCase(e.category)) {
                apiRegistered = autoRegisterApiEndpoint(key, value, "memory");
            }

            return Result.ok(saved, dbRegistered || dirRegistered || apiRegistered);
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

        if (ok && e != null) {
            if ("db_connection".equalsIgnoreCase(e.category)) {
                DbConnectionInfo reg = DbRegistry.get(e.key);
                if (reg != null && "memory".equals(reg.source)) {
                    DbRegistry.remove(e.key);
                    Log.info(LogSubsystem.RUNTIME, "auto-unregistered db connection: name='" + e.key + "'");
                }
            } else if ("named_directory".equalsIgnoreCase(e.category)) {
                DirectoryInfo reg = DirectoryRegistry.get(e.key);
                if (reg != null && "memory".equals(reg.source)) {
                    DirectoryRegistry.remove(e.key);
                    Log.info(LogSubsystem.RUNTIME, "auto-unregistered named directory: name='" + e.key + "'");
                }
            } else if ("api_endpoint".equalsIgnoreCase(e.category)) {
                ApiEndpointInfo reg = ApiEndpointRegistry.get(e.key);
                if (reg != null && "memory".equals(reg.source)) {
                    ApiEndpointRegistry.remove(e.key);
                    Log.info(LogSubsystem.RUNTIME, "auto-unregistered api endpoint: name='" + e.key + "'");
                }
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
            } else if ("named_directory".equalsIgnoreCase(e.category)) {
                DirectoryInfo reg = DirectoryRegistry.get(e.key);
                if (reg != null && "memory".equals(reg.source) && DirectoryRegistry.remove(e.key) != null) {
                    autoUnregistered++;
                }
            } else if ("api_endpoint".equalsIgnoreCase(e.category)) {
                ApiEndpointInfo reg = ApiEndpointRegistry.get(e.key);
                if (reg != null && "memory".equals(reg.source) && ApiEndpointRegistry.remove(e.key) != null) {
                    autoUnregistered++;
                }
            }
        }
        int n = store.deleteAll();
        if (autoUnregistered > 0) {
            Log.info(LogSubsystem.RUNTIME, "memory cleared: " + n + " entries removed, "
                    + autoUnregistered + " auto-unregistered resources");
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
    //  Восстановление из памяти при старте
    // ============================================================

    public static synchronized int rehydrateDbConnections() {
        if (!enabled()) return 0;
        List<MemoryEntry> entries = store.listByCategory("db_connection");
        if (entries.isEmpty()) return 0;

        int ok = 0, failed = 0;
        for (MemoryEntry e : entries) {
            boolean registered = autoRegisterDbConnection(e.key, e.value, "memory");
            if (registered) ok++; else failed++;
        }
        Log.info(LogSubsystem.RUNTIME, "rehydrateDbConnections: registered=" + ok
                + (failed > 0 ? ", failed=" + failed : "")
                + ", total in registry: " + DbRegistry.size());
        return ok;
    }

    public static synchronized int rehydrateNamedDirectories() {
        if (!enabled()) return 0;
        List<MemoryEntry> entries = store.listByCategory("named_directory");
        if (entries.isEmpty()) return 0;

        int ok = 0, failed = 0;
        for (MemoryEntry e : entries) {
            boolean registered = autoRegisterNamedDirectory(e.key, e.value, "memory");
            if (registered) ok++; else failed++;
        }
        Log.info(LogSubsystem.RUNTIME, "rehydrateNamedDirectories: registered=" + ok
                + (failed > 0 ? ", failed=" + failed : "")
                + ", total in registry: " + DirectoryRegistry.size());
        return ok;
    }

    /** Восстанавливает API-endpoint'ы из памяти (category="api_endpoint"). */
    public static synchronized int rehydrateApiEndpoints() {
        if (!enabled()) return 0;
        List<MemoryEntry> entries = store.listByCategory("api_endpoint");
        if (entries.isEmpty()) return 0;

        int ok = 0, failed = 0;
        for (MemoryEntry e : entries) {
            boolean registered = autoRegisterApiEndpoint(e.key, e.value, "memory");
            if (registered) ok++; else failed++;
        }
        Log.info(LogSubsystem.RUNTIME, "rehydrateApiEndpoints: registered=" + ok
                + (failed > 0 ? ", failed=" + failed : "")
                + ", total in registry: " + ApiEndpointRegistry.size());
        return ok;
    }

    // ============================================================
    //  Форматирование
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
    //  Авто-регистрация
    // ============================================================

    private static boolean autoRegisterDbConnection(String key, String value, String source) {
        if (key == null || key.isBlank() || value == null || value.isBlank()) return false;

        List<String> tokens = tokenize(value);
        if (tokens.isEmpty()) return false;

        String url = null;
        for (String t : tokens) {
            if (t.toLowerCase(Locale.ROOT).startsWith("jdbc:")) {
                url = t;
                break;
            }
        }
        if (url == null) return false;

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
                default -> { }
            }
        }

        DbConnectionInfo info = new DbConnectionInfo(
                key, type, url, user, password,
                source == null ? "memory" : source);
        if (!info.isValid()) return false;

        DbRegistry.put(info);
        Log.info(LogSubsystem.RUNTIME, "auto-registered db connection from memory: name='"
                + key + "' type=" + info.effectiveType() + " url=" + url);
        return true;
    }

    private static boolean autoRegisterNamedDirectory(String key, String value, String source) {
        if (key == null || key.isBlank() || value == null || value.isBlank()) return false;

        DirectoryInfo info = new DirectoryInfo(key, value, source == null ? "memory" : source);
        if (!info.isValid()) return false;

        DirectoryRegistry.put(info);
        Log.info(LogSubsystem.RUNTIME, "auto-registered named directory from memory: name='"
                + key + "' path=" + value);
        return true;
    }

    /**
     * Парсит value категории "api_endpoint":
     *   - "url=<url> [api_key=<key>]"   — канонический формат;
     *   - "<url> [api_key=<key>]"       — сокращённый (первый токен считается url).
     *
     * Примеры:
     *   "url=http://127.0.0.1:11434"
     *   "url=https://api.openai.com api_key=sk-..."
     *   "http://192.168.1.10:11434"
     */
    private static boolean autoRegisterApiEndpoint(String key, String value, String source) {
        if (key == null || key.isBlank() || value == null || value.isBlank()) return false;

        List<String> tokens = tokenize(value);
        if (tokens.isEmpty()) return false;

        String url = null;
        String apiKey = "";

        for (String t : tokens) {
            int eq = t.indexOf('=');
            if (eq > 0) {
                String k = t.substring(0, eq).toLowerCase(Locale.ROOT);
                String v = t.substring(eq + 1);
                switch (k) {
                    case "url" -> url = v;
                    case "api_key", "apikey", "key", "token" -> apiKey = v;
                    default -> { }
                }
            } else if (url == null && (t.startsWith("http://") || t.startsWith("https://"))) {
                url = t;
            }
        }

        if (url == null || url.isBlank()) return false;

        ApiEndpointInfo info = new ApiEndpointInfo(
                key, url, apiKey, source == null ? "memory" : source);
        if (!info.isValid()) return false;

        ApiEndpointRegistry.put(info);
        Log.info(LogSubsystem.RUNTIME, "auto-registered api endpoint from memory: name='"
                + key + "' url=" + info.url + " api_key=" + info.maskedApiKey());
        return true;
    }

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
}