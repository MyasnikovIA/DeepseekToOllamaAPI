package ru.miacomsoft.api;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * In-memory реестр файлов, загруженных через POST /anthropic/v1/files.
 * Ключ — file_id вида "file-<uuid>".
 *
 * При трансляции Anthropic → Ollama содержимое файла инлайнится
 * в поле images[] сообщения Ollama (base64) или в content.
 *
 * Живёт в памяти процесса: рестарт прокси = файлы теряются.
 * Клиент (проект 1) при следующей отправке со старым file_id получит
 * 400 invalid file_id и перезальёт файл через ensureServerId.
 *
 * ВВЕДЁН ЛИМИТ ПАМЯТИ:
 *   Суммарный объём файлов (в байтах, с учётом UTF-16 кодировки строк Java)
 *   не может превышать AppConfig.current().maxFileStorageBytes.
 *   При попытке добавить файл сверх лимита метод put() возвращает false,
 *   а обработчик отдаёт клиенту HTTP 507 Insufficient Storage.
 */
public final class FileRegistry {

    public static final class FileData {
        public final String name;
        public final String mimeType;
        public final String dataBase64;
        /**
         * Приблизительный объём оперативной памяти (в байтах),
         * который занимает этот файл в куче Java.
         */
        public final long sizeBytes;

        public FileData(String name, String mimeType, String dataBase64, long sizeBytes) {
            this.name = name;
            this.mimeType = mimeType;
            this.dataBase64 = dataBase64;
            this.sizeBytes = sizeBytes;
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

    /**
     * Пытается добавить файл в реестр.
     *
     * @return true  — файл добавлен, лимит не превышен;
     *         false — добавление отклонено: суммарный объём превысит
     *                 maxFileStorageBytes.
     */
    public static boolean put(String id, FileData f) {
        if (id == null || f == null) {
            return false;
        }

        long limit = AppConfig.current().maxFileStorageBytes;

        // Атомарно резервируем место в памяти, чтобы параллельные загрузки
        // не смогли превысить лимит.
        while (true) {
            long current = totalBytes.get();
            if (current + f.sizeBytes > limit) {
                return false;
            }
            if (totalBytes.compareAndSet(current, current + f.sizeBytes)) {
                break;
            }
        }

        // Если под этим же id уже был файл (крайне маловероятно из-за UUID,
        // но на всякий случай) — освобождаем его память.
        FileData old = files.put(id, f);
        if (old != null) {
            totalBytes.addAndGet(-old.sizeBytes);
        }
        return true;
    }

    public static FileData remove(String id) {
        if (id == null) {
            return null;
        }
        FileData f = files.remove(id);
        if (f != null) {
            totalBytes.addAndGet(-f.sizeBytes);
        }
        return f;
    }

    public static int size() {
        return files.size();
    }

    /** Текущий суммарный объём всех файлов в памяти (байт). */
    public static long getTotalBytes() {
        return totalBytes.get();
    }
}