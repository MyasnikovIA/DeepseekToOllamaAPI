package ru.miacomsoft.api.memory;

import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * SQLite-бэкенд долговременной памяти.
 *
 * Схема таблицы "memory":
 *   key TEXT PRIMARY KEY,
 *   value TEXT NOT NULL,
 *   category TEXT NOT NULL DEFAULT 'text',
 *   metadata TEXT,
 *   embedding BLOB,            -- float[] little-endian
 *   embedding_model TEXT,
 *   created_at INTEGER NOT NULL,
 *   updated_at INTEGER NOT NULL
 *
 * Все методы потокобезопасны (synchronized на экземпляре).
 * Соединение открыто на весь срок жизни объекта.
 */
public final class MemoryStore {

    private final Path dbPath;
    private Connection conn;

    public MemoryStore(Path dbPath) throws IOException {
        this.dbPath = dbPath.toAbsolutePath();
        try {
            Path parent = this.dbPath.getParent();
            if (parent != null) Files.createDirectories(parent);
            try { Class.forName("org.sqlite.JDBC"); } catch (ClassNotFoundException ignored) {}
            this.conn = DriverManager.getConnection("jdbc:sqlite:" + this.dbPath);
            initSchema();
            Log.info(LogSubsystem.RUNTIME, "memory DB opened: " + this.dbPath
                    + " (" + count() + " entries)");
        } catch (SQLException e) {
            throw new IOException("cannot open memory DB " + dbPath + ": " + e.getMessage(), e);
        }
    }

    private void initSchema() throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.executeUpdate(
                    "CREATE TABLE IF NOT EXISTS memory (" +
                            " key TEXT PRIMARY KEY," +
                            " value TEXT NOT NULL," +
                            " category TEXT NOT NULL DEFAULT 'text'," +
                            " metadata TEXT," +
                            " embedding BLOB," +
                            " embedding_model TEXT," +
                            " created_at INTEGER NOT NULL," +
                            " updated_at INTEGER NOT NULL" +
                            ")"
            );
            st.executeUpdate("CREATE INDEX IF NOT EXISTS idx_memory_category ON memory(category)");
            st.executeUpdate("CREATE INDEX IF NOT EXISTS idx_memory_updated ON memory(updated_at DESC)");
        }
    }

    public synchronized void close() {
        if (conn != null) {
            try { conn.close(); } catch (SQLException ignored) {}
            conn = null;
        }
    }

    /** Вставить или обновить (по key). */
    public synchronized void put(MemoryEntry e) throws SQLException {
        boolean exists = exists(e.key);
        long now = System.currentTimeMillis();
        byte[] emb = floatsToBytes(e.embedding);

        if (exists) {
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE memory SET value=?, category=?, metadata=?, embedding=?, " +
                            "embedding_model=?, updated_at=? WHERE key=?")) {
                ps.setString(1, e.value);
                ps.setString(2, e.category);
                ps.setString(3, e.metadata);
                ps.setBytes(4, emb);
                ps.setString(5, e.embeddingModel);
                ps.setLong(6, now);
                ps.setString(7, e.key);
                ps.executeUpdate();
            }
        } else {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO memory (key, value, category, metadata, embedding, " +
                            "embedding_model, created_at, updated_at) VALUES (?,?,?,?,?,?,?,?)")) {
                ps.setString(1, e.key);
                ps.setString(2, e.value);
                ps.setString(3, e.category);
                ps.setString(4, e.metadata);
                ps.setBytes(5, emb);
                ps.setString(6, e.embeddingModel);
                ps.setLong(7, now);
                ps.setLong(8, now);
                ps.executeUpdate();
            }
        }
    }

    public synchronized boolean exists(String key) {
        try (PreparedStatement ps = conn.prepareStatement("SELECT 1 FROM memory WHERE key = ?")) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            return false;
        }
    }

    public synchronized MemoryEntry get(String key) {
        try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM memory WHERE key = ?")) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) return read(rs);
            }
        } catch (SQLException e) {
            Log.warn(LogSubsystem.RUNTIME, "memory get failed: " + e.getMessage());
        }
        return null;
    }

    public synchronized boolean delete(String key) {
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM memory WHERE key = ?")) {
            ps.setString(1, key);
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            return false;
        }
    }

    public synchronized int deleteAll() {
        try (Statement st = conn.createStatement()) {
            return st.executeUpdate("DELETE FROM memory");
        } catch (SQLException e) {
            return 0;
        }
    }

    public synchronized List<MemoryEntry> listAll() {
        return select("SELECT * FROM memory ORDER BY updated_at DESC", null);
    }

    public synchronized List<MemoryEntry> listByCategory(String category) {
        return select("SELECT * FROM memory WHERE category = ? ORDER BY updated_at DESC", category);
    }

    private List<MemoryEntry> select(String sql, String arg) {
        List<MemoryEntry> result = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            if (arg != null) ps.setString(1, arg);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) result.add(read(rs));
            }
        } catch (SQLException e) {
            Log.warn(LogSubsystem.RUNTIME, "memory list failed: " + e.getMessage());
        }
        return result;
    }

    /**
     * Косинусный поиск по embedding. Возвращает до topK наиболее похожих
     * записей, у которых есть embedding и его модель совпадает с queryModel
     * (или queryModel == null — тогда принимаются любые модели, но только
     * с совпадающей размерностью вектора).
     */
    public synchronized List<MemoryEntry> searchSimilar(float[] query, String queryModel,
                                                        int topK, double minScore) {
        if (query == null || query.length == 0) return List.of();
        List<MemoryEntry> all = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT * FROM memory WHERE embedding IS NOT NULL")) {
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    MemoryEntry e = read(rs);
                    if (e.embedding != null && e.embedding.length == query.length) {
                        if (queryModel == null || queryModel.equals(e.embeddingModel)) {
                            all.add(e);
                        }
                    }
                }
            }
        } catch (SQLException e) {
            Log.warn(LogSubsystem.RUNTIME, "memory search failed: " + e.getMessage());
            return List.of();
        }

        List<Scored> scored = new ArrayList<>(all.size());
        for (MemoryEntry e : all) {
            double s = cosine(query, e.embedding);
            if (s >= minScore) scored.add(new Scored(e, s));
        }
        scored.sort((a, b) -> Double.compare(b.score, a.score));

        List<MemoryEntry> result = new ArrayList<>();
        for (int i = 0; i < Math.min(topK, scored.size()); i++) {
            result.add(scored.get(i).entry);
        }
        return result;
    }

    public synchronized int count() {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM memory")) {
            return rs.next() ? rs.getInt(1) : 0;
        } catch (SQLException e) {
            return 0;
        }
    }

    private static MemoryEntry read(ResultSet rs) throws SQLException {
        return new MemoryEntry(
                rs.getString("key"),
                rs.getString("value"),
                rs.getString("category"),
                rs.getString("metadata"),
                bytesToFloats(rs.getBytes("embedding")),
                rs.getString("embedding_model"),
                rs.getLong("created_at"),
                rs.getLong("updated_at")
        );
    }

    // ============================================================
    //  Утилиты
    // ============================================================

    public static byte[] floatsToBytes(float[] arr) {
        if (arr == null) return null;
        ByteBuffer bb = ByteBuffer.allocate(arr.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (float f : arr) bb.putFloat(f);
        return bb.array();
    }

    public static float[] bytesToFloats(byte[] b) {
        if (b == null || b.length == 0) return null;
        if (b.length % 4 != 0) return null;
        ByteBuffer bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
        float[] arr = new float[b.length / 4];
        for (int i = 0; i < arr.length; i++) arr[i] = bb.getFloat();
        return arr;
    }

    /** Косинусная близость; 0, если любой из векторов нулевой или разной длины. */
    public static double cosine(float[] a, float[] b) {
        if (a == null || b == null || a.length != b.length) return 0;
        double dot = 0, na = 0, nb = 0;
        for (int i = 0; i < a.length; i++) {
            dot += (double) a[i] * b[i];
            na  += (double) a[i] * a[i];
            nb  += (double) b[i] * b[i];
        }
        if (na == 0 || nb == 0) return 0;
        return dot / (Math.sqrt(na) * Math.sqrt(nb));
    }

    private static final class Scored {
        final MemoryEntry entry;
        final double score;
        Scored(MemoryEntry e, double s) { entry = e; score = s; }
    }
}