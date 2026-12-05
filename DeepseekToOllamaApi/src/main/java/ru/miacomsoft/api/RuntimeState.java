package ru.miacomsoft.api;

/**
 * Хранилище состояния времени выполнения.
 * Позволяет менять активную модель и режим эмбеддингов "на лету".
 */
public final class RuntimeState {

    private static volatile String activeModel = AppConfig.DEFAULT_MODEL;
    private static volatile boolean embeddingMode = false;

    private RuntimeState() {}

    public static String getActiveModel() {
        return activeModel;
    }

    public static boolean isEmbeddingMode() {
        return embeddingMode;
    }

    /**
     * Перегрузка для обратной совместимости (вызывается из Main.java).
     * Автоматически определяет режим эмбеддингов по имени модели.
     */
    public static void setActiveModel(String model) {
        setActiveModel(model, false);
    }

    /**
     * Основной метод установки модели.
     * @param model Имя модели
     * @param forceEmbed Принудительно включить режим эмбеддингов (если true)
     */
    public static void setActiveModel(String model, boolean forceEmbed) {
        if (model != null && !model.isBlank()) {
            activeModel = model.trim();
            // Если forceEmbed = true, включаем режим.
            // Иначе включаем, если в имени модели есть 'embed' или 'bert'
            String lower = activeModel.toLowerCase();
            embeddingMode = forceEmbed || lower.contains("embed") || lower.contains("bert");

            System.out.println("[Runtime] Active model: " + activeModel + " (Embedding Mode: " + embeddingMode + ")");
        }
    }
}