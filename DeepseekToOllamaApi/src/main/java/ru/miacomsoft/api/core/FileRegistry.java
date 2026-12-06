package ru.miacomsoft.api.core;

import ru.miacomsoft.api.utils.AppConfig;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * In-memory реестр файлов, загруженных через POST /anthropic/v1/files.
 * Ключ — file_id вида "file-<uuid>".
 */
public final class FileRegistry {

    public static final class FileData {
        public final String name;
        public final String mimeType;
        public final String dataBase64;
        public final long sizeBytes;

        public FileData(String name, String mimeType, String dataBase64, long sizeBytes) {
            this.name = name;
            this.mimeType = mimeType;
            this.dataBase64 = dataBase64;
            this.sizeBytes = sizeBytes;
        }
    }

    /**
     * Лёгкая проекция без dataBase64 — для листинга в команде "file:".
     * Не копирует base64, поэтому дешёвая даже при больших файлах.
     */
    public static final class Entry {
        public final String id;
        public final String name;
        public final String mimeType;
        public final long sizeBytes;

        Entry(String id, FileData f) {
            this.id = id;
            this.name = f.name;
            this.mimeType = f.mimeType;
            this.sizeBytes = f.sizeBytes;
        }
    }

    private static final Map<String, FileData> files = new ConcurrentHashMap<>();
    private static final AtomicLong totalBytes = new AtomicLong(0);

    private FileRegistry() {}

    public static String generateId() {
        return "file-" + UUID.randomUUID().toString().replace("-", "").substring(0, 24);
    }

    public static FileData get(String id) {
        return id == null ? null : files.get(id);
    }

    public static boolean put(String id, FileData f) {
        if (id == null || f == null) return false;

        long limit = AppConfig.current().maxFileStorageBytes;

        while (true) {
            long current = totalBytes.get();
            if (current + f.sizeBytes > limit) return false;
            if (totalBytes.compareAndSet(current, current + f.sizeBytes)) break;
        }

        FileData old = files.put(id, f);
        if (old != null) totalBytes.addAndGet(-old.sizeBytes);
        return true;
    }

    public static FileData remove(String id) {
        if (id == null) return null;
        FileData f = files.remove(id);
        if (f != null) totalBytes.addAndGet(-f.sizeBytes);
        return f;
    }

    public static int size() {
        return files.size();
    }

    public static long getTotalBytes() {
        return totalBytes.get();
    }

    /** Снимок всех файлов (без base64) — для команды "file: list". */
    public static List<Entry> list() {
        List<Entry> out = new ArrayList<>(files.size());
        for (Map.Entry<String, FileData> e : files.entrySet()) {
            out.add(new Entry(e.getKey(), e.getValue()));
        }
        out.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
        return out;
    }
}