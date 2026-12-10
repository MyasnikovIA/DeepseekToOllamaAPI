package ru.miacomsoft.api;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.json.JSONArray;
import org.json.JSONObject;
import ru.miacomsoft.api.anthropic.AnthropicRouter;
import ru.miacomsoft.api.core.ApiEndpointRegistry;
import ru.miacomsoft.api.core.DirectoryRegistry;
import ru.miacomsoft.api.core.OllamaClient;
import ru.miacomsoft.api.core.RuntimeState;
import ru.miacomsoft.api.core.TtsHandler; // <--- ДОБАВЛЕН ИМПОРТ
import ru.miacomsoft.api.db.DbRegistry;
import ru.miacomsoft.api.hermes.HermesRouter;
import ru.miacomsoft.api.memory.MemoryService;
import ru.miacomsoft.api.python.PythonSession;
import ru.miacomsoft.api.utils.AppConfig;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;

public class Main {

    private static volatile String cachedModel = null;

    public static void main(String[] args) throws Exception {
        // 1. Конфигурация
        AppConfig.set(AppConfig.load(args));
        AppConfig cfg = AppConfig.current();

        // 2. Workspace
        AppConfig.ensureWorkspace();

        // 3. Именованные каталоги
        DirectoryRegistry.loadFromJson(cfg.namedDirectories);

        // 4. Подключения к БД
        DbRegistry.loadFromJson(cfg.dbConnections);

        // 5. API-endpoint'ы из config.json (source="config")
        ApiEndpointRegistry.loadFromJson(cfg.apiEndpoints);

        // 6. Долговременная память
        MemoryService.init();

        // 7. Восстановление из памяти (перекрывает config)
        MemoryService.rehydrateDbConnections();
        MemoryService.rehydrateNamedDirectories();
        MemoryService.rehydrateApiEndpoints();

        // Если в реестре endpoint'ов пусто — добавим "local" из cfg.ollamaUrl,
        // чтобы `model:list`, `model:use` и т.п. работали сразу после старта.
        if (ApiEndpointRegistry.isEmpty()) {
            ru.miacomsoft.api.core.ApiEndpointInfo local =
                    new ru.miacomsoft.api.core.ApiEndpointInfo(
                            RuntimeState.DEFAULT_ENDPOINT_NAME,
                            cfg.ollamaUrl, "", "config");
            ApiEndpointRegistry.put(local);
            Log.info(LogSubsystem.SERVER, "registered default endpoint '"
                    + RuntimeState.DEFAULT_ENDPOINT_NAME + "' → " + cfg.ollamaUrl);
        }

        // 8. Диагностика
        Log.info(LogSubsystem.SERVER, "DeepSeek (Anthropic API) → Ollama proxy");
        Log.info(LogSubsystem.SERVER, "config: " + cfg);
        Log.info(LogSubsystem.SERVER, "listen:  http://127.0.0.1:" + cfg.port);
        Log.info(LogSubsystem.SERVER, "ollama:  " + cfg.ollamaUrl);
        Log.info(LogSubsystem.SERVER, "workspace: " + cfg.workspaceDir);
        Log.info(LogSubsystem.SERVER, "named_directories: " + (DirectoryRegistry.isEmpty()
                ? "<none>" : DirectoryRegistry.size() + " -> " + String.join(", ", DirectoryRegistry.list().stream().map(d -> d.name).toList())));
        Log.info(LogSubsystem.SERVER, "db_connections: " + (DbRegistry.isEmpty()
                ? "<none>" : DbRegistry.size() + " -> " + String.join(", ", DbRegistry.list().stream().map(c -> c.name).toList())));
        Log.info(LogSubsystem.SERVER, "api_endpoints: " + (ApiEndpointRegistry.isEmpty()
                ? "<none>"
                : ApiEndpointRegistry.size() + " -> " + ApiEndpointRegistry.summaryWithSources()));
        Log.info(LogSubsystem.SERVER, "memory: " + (MemoryService.enabled()
                ? "enabled (entries=" + MemoryService.count() + ")" : "disabled"));
        Log.info(LogSubsystem.SERVER, "python: " + (cfg.allowLlmPython ? "enabled" : "disabled")
                + " (exe=" + (cfg.pythonExecutable == null || cfg.pythonExecutable.isBlank()
                ? "<auto>" : cfg.pythonExecutable)
                + ", idle_timeout_sec=" + cfg.pythonSessionIdleTimeoutSec + ")");
        Log.info(LogSubsystem.SERVER, "tts (govorilka): " + (cfg.govorilkaDir.isEmpty() ? "<disabled>" : cfg.govorilkaDir)
                + " (voice=" + cfg.govorilkaVoice + ", speed=" + cfg.govorilkaSpeed + ")");
        System.out.println();

        // 9. Shutdown hook — убить Python subprocess при выходе JVM
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try { PythonSession.stop(); } catch (Exception ignored) {}
        }, "python-session-shutdown"));

        // 10. Активный endpoint + выбор модели
        RuntimeState.setActiveEndpointName(ApiEndpointRegistry.firstEndpointName());

        // 11. HTTP-сервер
        HttpServer server = HttpServer.create(new InetSocketAddress(cfg.port), 0);
        server.setExecutor(Executors.newCachedThreadPool());

        AnthropicRouter.register(server);
        HermesRouter.register(server);

        // Публичный эндпоинт конфигурации для клиента (system_prompt, temperature).
        server.createContext("/api/config/public", ru.miacomsoft.api.core.PublicConfigHandler::handle);

        // === РЕГИСТРАЦИЯ TTS ЭНДПОИНТОВ ===
        server.createContext("/api/tts/say", TtsHandler::handleSay);
        server.createContext("/api/tts/wav", TtsHandler::handleWav);
        server.createContext("/api/tts/stop", TtsHandler::handleStop);

        // Новый эндпоинт для ChatDemoNodeJS
        server.createContext("/v1/tools/tts", TtsHandler::handleV1ToolsTts);

        // Умный диспетчер для списков моделей (разрешает конфликт путей /v1/models)
        server.createContext("/v1/models", Main::handleModels);
        server.createContext("/models", Main::handleModels);

        server.start();

        Log.info(LogSubsystem.SERVER, "ready");

        List<String> installed = listInstalledModels();
        cachedModel = chooseModel(installed, cfg.model);
        RuntimeState.setActiveModel(cachedModel);
        Log.info(LogSubsystem.SERVER, "selected endpoint: " + RuntimeState.getActiveEndpointName()
                + " (" + RuntimeState.getActiveEndpointUrl() + ")");
        Log.info(LogSubsystem.SERVER, "selected model: " + cachedModel);
        System.out.println();

        Log.info(LogSubsystem.SERVER, "ready");
    }

    /**
     * Умный диспетчер путей /v1/models и /models.
     * Определяет, какой клиент прислал запрос (Anthropic или OpenAI),
     * по наличию специфичных заголовков, и вызывает нужный обработчик.
     */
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