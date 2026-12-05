package ru.miacomsoft.api;

import com.sun.net.httpserver.HttpServer;
import org.json.JSONArray;
import org.json.JSONObject;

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

        System.out.println("[Main] DeepSeek (Anthropic API) → Ollama proxy");
        System.out.println("[Main] config: " + cfg);
        System.out.println("[Main] listen:  http://127.0.0.1:" + cfg.port);
        System.out.println("[Main] ollama:  " + cfg.ollamaUrl);
        System.out.println("[Main] api_keys: " + (cfg.apiKeys.isEmpty()
                ? "<empty → any non-empty key accepted>"
                : cfg.apiKeys.size() + " key(s)"));
        System.out.println();

        List<String> installed = listInstalledModels(cfg.ollamaUrl);

        cachedModel = chooseModel(installed, cfg.model);
        System.out.println("[Main] selected model: " + cachedModel);
        System.out.println();

        // Инициализируем RuntimeState выбранной моделью
        RuntimeState.setActiveModel(cachedModel);

        HttpServer server = HttpServer.create(new InetSocketAddress(cfg.port), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        AnthropicRouter.register(server);
        server.start();

        System.out.println("[Main] ready");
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
            System.out.println("[Main] /api/tags пуст или недоступен — "
                    + "используем \"" + preferredName + "\" без проверки");
            return preferredName;
        }

        if (installed.contains(preferredName)) {
            return preferredName;
        }

        if (installed.contains(AppConfig.DEFAULT_MODEL)) {
            System.out.println("[Main] WARNING: модель \"" + preferredName
                    + "\" не найдена в /api/tags. Доступные: " + installed);
            System.out.println("[Main]          берём DEFAULT_MODEL=\""
                    + AppConfig.DEFAULT_MODEL + "\"");
            return AppConfig.DEFAULT_MODEL;
        }

        String first = installed.get(0);
        System.out.println("[Main] WARNING: ни \"" + preferredName
                + "\", ни DEFAULT_MODEL не найдены в /api/tags. Доступные: " + installed);
        System.out.println("[Main]          берём первую доступную: \"" + first + "\"");
        return first;
    }

    private static List<String> listInstalledModels(String ollamaUrl) {
        List<String> names = new ArrayList<>();
        try {
            JSONObject tags = OllamaClient.tags();
            JSONArray models = tags.optJSONArray("models");
            if (models == null || models.length() == 0) {
                System.out.println("[Main] Ollama: моделей не найдено (пустой /api/tags)");
                return names;
            }

            System.out.println("[Main] Ollama: установлено моделей: " + models.length());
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
                System.out.println(line);
            }
        } catch (Exception e) {
            System.out.println("[Main] /api/tags failed: " + e.getMessage());
        }
        return names;
    }

    public static String resolveModelName() {
        if (cachedModel != null) return cachedModel;
        cachedModel = AppConfig.current().model;
        return cachedModel;
    }
}