package ru.miacomsoft.api;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory реестр файлов, загруженных через POST /anthropic/v1/files.
 * Ключ — file_id вида "file-<uuid>".
 *
 * При трансляции Anthropic → Ollama содержимое файла инлайнится
 * в поле images[] сообщения Ollama (base64).
 *
 * Живёт в памяти процесса: рестарт прокси = файлы теряются.
 * Клиент (проект 1) при следующей отправке со старым file_id получит
 * 400 invalid file_id и перезальёт файл через ensureServerId.
 */
public final class FileRegistry {

    public static final class FileData {
        public final String name;
        public final String mimeType;
        public final String dataBase64;

        public FileData(String name, String mimeType, String dataBase64) {
            this.name = name;
            this.mimeType = mimeType;
            this.dataBase64 = dataBase64;
        }
    }

    private static final Map<String, FileData> files = new ConcurrentHashMap<>();

    private FileRegistry() {}

    public static String generateId() {
        return "file-" + UUID.randomUUID().toString().replace("-", "").substring(0, 24);
    }

    public static FileData get(String id) { return id == null ? null : files.get(id); }

    public static void put(String id, FileData f) {
        if (id != null && f != null) files.put(id, f);
    }

    public static FileData remove(String id) {
        return id == null ? null : files.remove(id);
    }

    public static int size() { return files.size(); }
}