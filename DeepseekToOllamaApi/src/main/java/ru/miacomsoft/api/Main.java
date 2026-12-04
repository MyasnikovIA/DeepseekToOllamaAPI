package ru.miacomsoft.api;

import com.sun.net.httpserver.HttpServer;
import org.json.JSONArray;
import org.json.JSONObject;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executors;

/**
 * Точка входа прокси.
 *
 * Конфигурация (порт, ollama_url, model, api_keys) загружается из
 * config.json (см. AppConfig). Путь можно задать:
 *   -Dconfig=<path>  или первым аргументом командной строки.
 * Если файла нет — встроенные значения (порт 8082, локальная Ollama и т.д.).
 *
 * При старте печатает список моделей Ollama и выбранную модель:
 *   1) config.json → model, если такая есть в /api/tags;
 *   2) -Dollama.model=<name>, если такая есть в /api/tags;
 *   3) DEFAULT_MODEL, если есть;
 *   4) первая модель из /api/tags;
 *   5) config.json → model (или DEFAULT_MODEL), если /api/tags недоступен.
 */
public class Main {

    private static volatile String cachedModel = null;

    public static void main(String[] args) throws Exception {
        // ---------- 0) конфиг ----------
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

        // ---------- 1) напечатать список моделей ----------
        List<String> installed = listInstalledModels(cfg.ollamaUrl);

        // ---------- 2) выбрать модель ----------
        cachedModel = chooseModel(installed, cfg.model);
        System.out.println("[Main] selected model: " + cachedModel);
        System.out.println();

        // ---------- 3) старт сервера ----------
        HttpServer server = HttpServer.create(new InetSocketAddress(cfg.port), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        AnthropicRouter.register(server);
        server.start();

        System.out.println("[Main] ready");
    }

    /**
     * Выбор модели:
     *   1) config.model  (или -Dollama.model=), если есть в /api/tags;
     *   2) DEFAULT_MODEL, если есть в /api/tags;
     *   3) первая из /api/tags;
     *   4) config.model (или DEFAULT_MODEL), если /api/tags недоступен.
     */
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

    /**
     * Возвращает имена моделей из /api/tags. При ошибке — печатает и
     * возвращает пустой список.
     */
    private static List<String> listInstalledModels(String ollamaUrl) {
        List<String> names = new ArrayList<>();
        try {
            JSONObject tags = OllamaClient.tags();
            JSONArray models = tags.optJSONArray("models");
            if (models == null || models.length() == 0) {
                System.out.println("[Main] Ollama: моделей не найдено (пустой /api/tags)");
                System.out.println("[Main] подсказка: `ollama pull llama3.1` на сервере "
                        + ollamaUrl);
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
            System.out.println("[Main] проверьте, что Ollama запущен: " + ollamaUrl);
        }
        return names;
    }

    /**
     * Имя модели для запросов /api/chat. Возвращает уже выбранную при старте
     * модель (cachedModel). Оставлено для обратной совместимости — новые
     * обработчики читают AppConfig.current().model напрямую.
     */
    public static String resolveModelName() {
        if (cachedModel != null) return cachedModel;
        cachedModel = AppConfig.current().model;
        return cachedModel;
    }
}