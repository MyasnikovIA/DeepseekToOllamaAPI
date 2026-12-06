package ru.miacomsoft.api.memory;

/**
 * Одна запись долговременной памяти.
 *
 * Поля:
 *   key      — произвольный текстовый ключ (уникальный в пределах БД);
 *   value    — полезное содержимое (текст, команда, параметры подключения и т.п.);
 *   category — "text" (по умолчанию), "command", "db_connection", … — свободная строка;
 *   metadata — необязательный JSON-объект (доп. поля, теги, источник);
 *   embedding — вектор эмбеддинга (может быть null, если embedding не вычислен);
 *   embeddingModel — имя модели, которой вычислен вектор (для фильтра поиска);
 *   createdAt / updatedAt — метки времени в миллисекундах (UTC epoch).
 *
 * Категория — informational: retrieval по embedding работает по всем категориям,
 * чтобы LLM могла находить «команды» и «db_connection» тем же запросом.
 */
public final class MemoryEntry {

    public final String key;
    public final String value;
    public final String category;
    public final String metadata;
    public final float[] embedding;
    public final String embeddingModel;
    public final long createdAt;
    public final long updatedAt;

    public MemoryEntry(String key, String value, String category, String metadata,
                       float[] embedding, String embeddingModel,
                       long createdAt, long updatedAt) {
        this.key = key;
        this.value = value;
        this.category = (category == null || category.isBlank()) ? "text" : category;
        this.metadata = metadata;
        this.embedding = embedding;
        this.embeddingModel = embeddingModel;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    public boolean hasEmbedding() {
        return embedding != null && embedding.length > 0 && embeddingModel != null;
    }

    @Override
    public String toString() {
        return "MemoryEntry{key='" + key + "', category='" + category
                + "', value.length=" + (value == null ? 0 : value.length())
                + ", embedding=" + (embedding == null ? "none" : embedding.length + "d")
                + "}";
    }
}