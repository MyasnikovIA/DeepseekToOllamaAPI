package ru.miacomsoft.api;

import com.sun.net.httpserver.HttpServer;
import org.json.JSONArray;
import org.json.JSONObject;
import ru.miacomsoft.api.anthropic.AnthropicRouter;
import ru.miacomsoft.api.core.DirectoryRegistry;
import ru.miacomsoft.api.core.OllamaClient;
import ru.miacomsoft.api.core.RuntimeState;
import ru.miacomsoft.api.db.DbRegistry;
import ru.miacomsoft.api.hermes.HermesRouter;
import ru.miacomsoft.api.memory.MemoryService;
import ru.miacomsoft.api.utils.AppConfig;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executors;

public class Main {

    private static volatile String cachedModel = null;

    public static void main(String[] args) throws Exception {
        // 1. Загружаем конфигурацию
        AppConfig.set(AppConfig.load(args));
        AppConfig cfg = AppConfig.current();

        // 2. Проверяем и создаём рабочую директорию (workspace)
        // Если путь относительный, он будет преобразован в абсолютный и сохранён в config.json
        AppConfig.ensureWorkspace();

        // 3. Загружаем именованные каталоги из конфига
        DirectoryRegistry.loadFromJson(cfg.namedDirectories);

        // 4. Загружаем подключения к БД из конфига
        DbRegistry.loadFromJson(cfg.dbConnections);

        // 5. Инициализируем долговременную память (SQLite)
        MemoryService.init();

        // 6. Восстанавливаем данные из памяти (они перекрывают config.json)
        MemoryService.rehydrateDbConnections();
        MemoryService.rehydrateNamedDirectories();

        // 7. Выводим диагностику
        Log.info(LogSubsystem.SERVER, "DeepSeek (Anthropic API) → Ollama proxy");
        Log.info(LogSubsystem.SERVER, "config: " + cfg);
        Log.info(LogSubsystem.SERVER, "listen:  http://127.0.0.1:" + cfg.port);
        Log.info(LogSubsystem.SERVER, "ollama:  " + cfg.ollamaUrl);
        Log.info(LogSubsystem.SERVER, "workspace: " + cfg.workspaceDir);
        Log.info(LogSubsystem.SERVER, "named_directories: " + (DirectoryRegistry.isEmpty()
                ? "<none>" : DirectoryRegistry.size() + " -> " + String.join(", ", DirectoryRegistry.list().stream().map(d -> d.name).toList())));
        Log.info(LogSubsystem.SERVER, "db_connections: " + (DbRegistry.isEmpty()
                ? "<none>" : DbRegistry.size() + " -> " + String.join(", ", DbRegistry.list().stream().map(c -> c.name).toList())));
        Log.info(LogSubsystem.SERVER, "memory: " + (MemoryService.enabled()
                ? "enabled (entries=" + MemoryService.count() + ")" : "disabled"));
        System.out.println();

        // 8. Выбираем модель Ollama
        List<String> installed = listInstalledModels(cfg.ollamaUrl);
        cachedModel = chooseModel(installed, cfg.model);
        Log.info(LogSubsystem.SERVER, "selected model: " + cachedModel);
        System.out.println();

        RuntimeState.setActiveModel(cachedModel);

        // 9. Запускаем HTTP-сервер
        HttpServer server = HttpServer.create(new InetSocketAddress(cfg.port), 0);
        server.setExecutor(Executors.newCachedThreadPool());

        AnthropicRouter.register(server);
        HermesRouter.register(server);

        server.start();

        Log.info(LogSubsystem.SERVER, "ready");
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

    private static List<String> listInstalledModels(String ollamaUrl) {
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