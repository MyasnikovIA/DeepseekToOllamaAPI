package ru.miacomsoft.api;

import com.sun.net.httpserver.HttpServer;
import org.json.JSONArray;
import org.json.JSONObject;
import ru.miacomsoft.api.anthropic.AnthropicRouter;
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
        AppConfig.set(AppConfig.load(args));
        AppConfig cfg = AppConfig.current();

        // Загружаем именованные подключения к БД (Oracle/PostgreSQL/SQLite/…)
        DbRegistry.loadFromJson(cfg.dbConnections);

        // Инициализируем долговременную память (SQLite + embeddings)
        MemoryService.init();

        // Накатываем поверх конфига все db_connection, хранящиеся в памяти.
        // Записи из памяти перекрывают одноимённые из config.json.
        // Благодаря этому пользователь может держать подключения ТОЛЬКО
        // в долговременной памяти — они переживают рестарт процесса.
        int rehydrated = MemoryService.rehydrateDbConnections();

        Log.info(LogSubsystem.SERVER, "DeepSeek (Anthropic API) → Ollama proxy");
        Log.info(LogSubsystem.SERVER, "config: " + cfg);
        Log.info(LogSubsystem.SERVER, "listen:  http://127.0.0.1:" + cfg.port);
        Log.info(LogSubsystem.SERVER, "ollama:  " + cfg.ollamaUrl);
        Log.info(LogSubsystem.SERVER, "api_keys: " + (cfg.apiKeys.isEmpty()
                ? "<empty → any non-empty key accepted>"
                : cfg.apiKeys.size() + " key(s)"));
        Log.info(LogSubsystem.SERVER, "db_connections: " + (DbRegistry.isEmpty()
                ? "<none>"
                : DbRegistry.size() + " -> " + DbRegistry.summaryWithSources()
                + (rehydrated > 0 ? " (+" + rehydrated + " from memory)" : "")));
        Log.info(LogSubsystem.SERVER, "memory: " + (MemoryService.enabled()
                ? "enabled (entries=" + MemoryService.count()
                + ", embedding_model=" + MemoryService.getEmbeddingModel() + ")"
                : "disabled (" + MemoryService.initError() + ")"));
        System.out.println();

        List<String> installed = listInstalledModels(cfg.ollamaUrl);

        cachedModel = chooseModel(installed, cfg.model);
        Log.info(LogSubsystem.SERVER, "selected model: " + cachedModel);
        System.out.println();

        RuntimeState.setActiveModel(cachedModel);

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

        if (installed.isEmpty()) {
            Log.warn(LogSubsystem.SERVER, "/api/tags пуст или недоступен — "
                    + "используем \"" + preferredName + "\" без проверки");
            return preferredName;
        }

        if (installed.contains(preferredName)) {
            return preferredName;
        }

        if (installed.contains(AppConfig.DEFAULT_MODEL)) {
            Log.warn(LogSubsystem.SERVER, "модель \"" + preferredName
                    + "\" не найдена в /api/tags. Доступные: " + installed);
            Log.warn(LogSubsystem.SERVER, "берём DEFAULT_MODEL=\""
                    + AppConfig.DEFAULT_MODEL + "\"");
            return AppConfig.DEFAULT_MODEL;
        }

        String first = installed.get(0);
        Log.warn(LogSubsystem.SERVER, "ни \"" + preferredName
                + "\", ни DEFAULT_MODEL не найдены в /api/tags. Доступные: " + installed);
        Log.warn(LogSubsystem.SERVER, "берём первую доступную: \"" + first + "\"");
        return first;
    }

    private static List<String> listInstalledModels(String ollamaUrl) {
        List<String> names = new ArrayList<>();
        try {
            JSONObject tags = OllamaClient.tags();
            JSONArray models = tags.optJSONArray("models");
            if (models == null || models.length() == 0) {
                Log.info(LogSubsystem.SERVER, "Ollama: моделей не найдено (пустой /api/tags)");
                return names;
            }

            Log.info(LogSubsystem.SERVER, "Ollama: установлено моделей: " + models.length());
            for (int i = 0; i < models.length(); i++) {
                JSONObject m = models.optJSONObject(i);
                if (m == null) continue;
                String name = m.optString("name", "");
                if (name.isEmpty()) continue;
                names.add(name);

                StringBuilder line = new StringBuilder();
                line.append("  ").append(i + 1).append(". ").append(name);

                long size = m.optLong("size", 0);
                if (size > 0) {
                    line.append("  (")
                            .append(String.format(Locale.ROOT, "%.2f",
                                    size / 1024.0 / 1024.0 / 1024.0))
                            .append(" GB)");
                }

                JSONObject details = m.optJSONObject("details");
                if (details != null) {
                    String family = details.optString("family", "");
                    String params = details.optString("parameter_size", "");
                    String quant  = details.optString("quantization_level", "");
                    StringBuilder d = new StringBuilder();
                    if (!family.isEmpty()) d.append(family);
                    if (!params.isEmpty()) {
                        if (d.length() > 0) d.append(", ");
                        d.append(params);
                    }
                    if (!quant.isEmpty()) {
                        if (d.length() > 0) d.append(", ");
                        d.append(quant);
                    }
                    if (d.length() > 0) line.append("  [").append(d).append("]");
                }
                Log.info(LogSubsystem.SERVER, line.toString());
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