package ru.miacomsoft.api;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.json.JSONArray;
import org.json.JSONObject;
import ru.miacomsoft.api.anthropic.AnthropicRouter;
import ru.miacomsoft.api.asr.VoskEngine;
import ru.miacomsoft.api.core.ApiEndpointRegistry;
import ru.miacomsoft.api.core.AsrHandler;
import ru.miacomsoft.api.core.DirectoryRegistry;
import ru.miacomsoft.api.core.OllamaClient;
import ru.miacomsoft.api.core.RuntimeState;
import ru.miacomsoft.api.core.TtsHandler;
import ru.miacomsoft.api.db.DbRegistry;
import ru.miacomsoft.api.hermes.HermesRouter;
import ru.miacomsoft.api.memory.MemoryService;
import ru.miacomsoft.api.python.PythonSession;
import ru.miacomsoft.api.utils.AppConfig;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;

public class Main {

    private static volatile String cachedModel = null;

    public static void main(String[] args) throws Exception {
        // ВАЖНО: для корректной работы Vosk (JNA) на Windows с русскими буквами
        System.setProperty("jna.encoding", "UTF-8");

        // 1. Конфигурация
        AppConfig.set(AppConfig.load(args));
        AppConfig cfg = AppConfig.current();

        // 2. Workspace
        AppConfig.ensureWorkspace();

        // 3. Именованные каталоги
        DirectoryRegistry.loadFromJson(cfg.namedDirectories);

        // 4. Подключения к БД
        DbRegistry.loadFromJson(cfg.dbConnections);

        // 5. API-endpoint'ы из config.json
        ApiEndpointRegistry.loadFromJson(cfg.apiEndpoints);

        // 6. Долговременная память
        MemoryService.init();
        MemoryService.rehydrateDbConnections();
        MemoryService.rehydrateNamedDirectories();
        MemoryService.rehydrateApiEndpoints();

        if (ApiEndpointRegistry.isEmpty()) {
            ru.miacomsoft.api.core.ApiEndpointInfo local =
                    new ru.miacomsoft.api.core.ApiEndpointInfo(
                            RuntimeState.DEFAULT_ENDPOINT_NAME,
                            cfg.ollamaUrl, "", "config");
            ApiEndpointRegistry.put(local);
        }

        // =================================================================
        // === БЛОКИРУЮЩАЯ ИНИЦИАЛИЗАЦИЯ VOSK (ASR) ПРИ СТАРТЕ ===
        // =================================================================
        boolean voskReady = false;
        try {
            Path modelPath = Paths.get(cfg.voskModelPath);
            if (!modelPath.isAbsolute()) {
                modelPath = Paths.get(System.getProperty("user.dir")).resolve(cfg.voskModelPath).normalize();
            }

            if (Files.exists(modelPath)) {
                // Вызов блокирует поток, пока модель не загрузится в RAM
                VoskEngine.init(modelPath.toString(), cfg.voskSampleRate);
                voskReady = true;
            } else {
                Log.error(LogSubsystem.SERVER, "❌ КРИТИЧЕСКАЯ ОШИБКА: Папка с моделью Vosk не найдена: " + modelPath.toAbsolutePath());
                Log.error(LogSubsystem.SERVER, "Укажите правильный путь в config.json -> vosk_model_path");
            }
        } catch (Exception e) {
            Log.error(LogSubsystem.SERVER, "❌ Ошибка загрузки модели Vosk: " + e.getMessage());
            e.printStackTrace();
        }

        // 8. Диагностика (выводится после загрузки Vosk)
        Log.info(LogSubsystem.SERVER, "DeepSeek (Anthropic API) → Ollama proxy");
        // ... (остальные логи) ...
        Log.info(LogSubsystem.SERVER, "asr (vosk): " + (voskReady ? "✅ enabled" : "❌ disabled"));
        System.out.println();

        // 9. Shutdown hook
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try { PythonSession.stop(); } catch (Exception ignored) {}
            VoskEngine.close();
        }, "shutdown-hook"));

        // 10. Активный endpoint
        RuntimeState.setActiveEndpointName(ApiEndpointRegistry.firstEndpointName());

        // 11. HTTP-сервер (Запускается ТОЛЬКО ПОСЛЕ загрузки Vosk)
        HttpServer server = HttpServer.create(new InetSocketAddress(cfg.port), 0);
        server.setExecutor(Executors.newCachedThreadPool());

        AnthropicRouter.register(server);
        HermesRouter.register(server);

        server.createContext("/api/config/public", ru.miacomsoft.api.core.PublicConfigHandler::handle);

        // TTS Эндпоинты
        server.createContext("/api/tts/say", TtsHandler::handleSay);
        server.createContext("/api/tts/wav", TtsHandler::handleWav);
        server.createContext("/api/tts/stop", TtsHandler::handleStop);
        server.createContext("/v1/tools/tts", TtsHandler::handleV1ToolsTts);

        // ASR Эндпоинты
        server.createContext("/v1/tools/asr", AsrHandler::handleAsr);
        server.createContext("/health", AsrHandler::handleHealth);

        // Модели
        server.createContext("/v1/models", Main::handleModels);
        server.createContext("/models", Main::handleModels);

        server.start();

        List<String> installed = listInstalledModels();
        cachedModel = chooseModel(installed, cfg.model);
        RuntimeState.setActiveModel(cachedModel);

        Log.info(LogSubsystem.SERVER, "selected endpoint: " + RuntimeState.getActiveEndpointName()
                + " (" + RuntimeState.getActiveEndpointUrl() + ")");
        Log.info(LogSubsystem.SERVER, "selected model: " + cachedModel);
        Log.info(LogSubsystem.SERVER, "ready");
        System.out.println();
    }

    private static void handleModels(HttpExchange ex) throws IOException {
        String anthropicVersion = ex.getRequestHeaders().getFirst("anthropic-version");
        String xApiKey = ex.getRequestHeaders().getFirst("x-api-key");

        if (anthropicVersion != null || xApiKey != null) {
            ru.miacomsoft.api.anthropic.AnthropicModelListHandler.handle(ex);
        } else {
            ru.miacomsoft.api.hermes.OpenAIModelsHandler.handle(ex);
        }
    }

    private static String chooseModel(List<String> installed, String preferred) {
        String explicit = System.getProperty("ollama.model");
        boolean hasExplicitFlag = explicit != null && !explicit.isBlank();
        String preferredName = hasExplicitFlag
                ? explicit.trim()
                : (preferred == null || preferred.isBlank()
                ? AppConfig.DEFAULT_MODEL
                : preferred.trim());

        if (installed.isEmpty()) return preferredName;
        if (installed.contains(preferredName)) return preferredName;
        if (installed.contains(AppConfig.DEFAULT_MODEL)) return AppConfig.DEFAULT_MODEL;
        return installed.get(0);
    }

    private static List<String> listInstalledModels() {
        List<String> names = new ArrayList<>();
        try {
            JSONObject tags = OllamaClient.tags();
            JSONArray models = tags.optJSONArray("models");
            if (models != null) {
                for (int i = 0; i < models.length(); i++) {
                    JSONObject m = models.optJSONObject(i);
                    if (m != null && !m.optString("name", "").isEmpty()) {
                        names.add(m.optString("name"));
                    }
                }
            }
        } catch (Exception e) {
            Log.warn(LogSubsystem.SERVER, "/api/tags failed: " + e.getMessage());
        }
        return names;
    }

    public static String resolveModelName() {
        if (cachedModel != null) return cachedModel;
        cachedModel = AppConfig.current().model;
        return cachedModel;
    }
}