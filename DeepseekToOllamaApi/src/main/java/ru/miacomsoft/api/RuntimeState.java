package ru.miacomsoft.api;

/**
 * Хранилище состояния времени выполнения.
 * Позволяет менять активную модель "на лету" без изменения config.json
 * и перезапуска сервера.
 */
public final class RuntimeState {

    private static volatile String activeModel = AppConfig.DEFAULT_MODEL;

    private RuntimeState() {}

    public static String getActiveModel() {
        return activeModel;
    }

    public static void setActiveModel(String model) {
        if (model != null && !model.isBlank()) {
            activeModel = model.trim();
            System.out.println("[Runtime] Active model changed to: " + activeModel);
        }
    }
}