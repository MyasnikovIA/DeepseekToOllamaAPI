package ru.miacomsoft.api;

import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

public class AppConfig {
    private static AppConfig instance;
    private static final Path CONFIG_PATH = Paths.get("app_config.json");

    private String apiOrigin = "http://127.0.0.1:8082";
    private String apiKey = "local-dev";
    private String model = "deepseek-flash";
    private double temperature = 0.7;
    private String systemPrompt = "该助手为DeepSeek，由深度求索公司创造。";

    private AppConfig() {}

    public static synchronized AppConfig getInstance() {
        if (instance == null) {
            instance = new AppConfig();
        }
        return instance;
    }

    // ============================================================
    //  Загрузка / Сохранение
    // ============================================================

    public void load() {
        if (!Files.exists(CONFIG_PATH)) {
            save(); // Создаем файл со значениями по умолчанию
            return;
        }
        try {
            String raw = Files.readString(CONFIG_PATH, StandardCharsets.UTF_8);
            JSONObject obj = new JSONObject(raw);
            apiOrigin = obj.optString("apiOrigin", apiOrigin);
            apiKey = obj.optString("apiKey", apiKey);
            model = obj.optString("model", model);
            temperature = obj.optDouble("temperature", temperature);
            systemPrompt = obj.optString("systemPrompt", systemPrompt);
        } catch (Exception e) {
            System.err.println("Ошибка загрузки конфига: " + e.getMessage());
        }
    }

    public void save() {
        try {
            JSONObject obj = new JSONObject();
            obj.put("apiOrigin", apiOrigin);
            obj.put("apiKey", apiKey);
            obj.put("model", model);
            obj.put("temperature", temperature);
            obj.put("systemPrompt", systemPrompt);
            Files.writeString(CONFIG_PATH, obj.toString(2), StandardCharsets.UTF_8);
        } catch (IOException e) {
            System.err.println("Ошибка сохранения конфига: " + e.getMessage());
        }
    }

    // ============================================================
    //  Геттеры и сеттеры
    // ============================================================

    public String getApiOrigin() { return apiOrigin; }
    public void setApiOrigin(String apiOrigin) { this.apiOrigin = apiOrigin; }

    public String getApiKey() { return apiKey; }
    public void setApiKey(String apiKey) { this.apiKey = apiKey; }

    public String getModel() { return model; }
    public void setModel(String model) { this.model = model; }

    public double getTemperature() { return temperature; }
    public void setTemperature(double temperature) { this.temperature = temperature; }

    public String getSystemPrompt() { return systemPrompt; }
    public void setSystemPrompt(String systemPrompt) { this.systemPrompt = systemPrompt; }
}