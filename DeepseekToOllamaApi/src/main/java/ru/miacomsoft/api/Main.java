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
 *   Порт прослушивания: 8082
 *   Ollama upstream:    http://192.168.15.126:11434
 *
 * При старте печатает в консоль список моделей, установленных на Ollama
 * (GET /api/tags). Модель для запросов /api/chat определяется так:
 *
 *   1) -Dollama.model=<name> — если такая модель есть в /api/tags;
 *   2) DEFAULT_MODEL         — если такая модель есть в /api/tags;
 *   3) первая модель из /api/tags;
 *   4) DEFAULT_MODEL как есть (только если /api/tags недоступен).
 *
 * Если явно указанная модель (-Dollama.model или DEFAULT_MODEL)
 * не найдена в списке — берётся первая доступная из /api/tags.
 */
public class Main {

    public static final int    PORT            = 8082;
    public static final String OLLAMA_BASE_URL = "http://192.168.15.126:11434";

    /**
     * Модель по умолчанию. Поменяйте на ту, что реально установлена
     * на Ollama (см. список в консоли при старте). Если её не окажется
     * в /api/tags — прокси возьмёт первую доступную.
     */
    public static final String DEFAULT_MODEL   = "deepseek-r1:8b";

    private static volatile String cachedModel = null;

    public static void main(String[] args) throws Exception {
        System.out.println("[Main] DeepSeek (Anthropic API) → Ollama proxy");
        System.out.println("[Main] listen:  http://127.0.0.1:" + PORT);
        System.out.println("[Main] ollama:  " + OLLAMA_BASE_URL);
        System.out.println();

        // ---------- 1) напечатать список моделей Ollama ----------
        List<String> installed = listInstalledModels();

        // ---------- 2) выбрать модель ----------
        cachedModel = chooseModel(installed);
        System.out.println("[Main] selected model: " + cachedModel);
        System.out.println();

        // ---------- 3) старт сервера ----------
        HttpServer server = HttpServer.create(new InetSocketAddress(PORT), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        AnthropicRouter.register(server);
        server.start();

        System.out.println("[Main] ready");
    }

    /**
     * Выбор модели:
     *   1) -Dollama.model=, если он есть в /api/tags;
     *   2) DEFAULT_MODEL, если он есть в /api/tags;
     *   3) первая из /api/tags;
     *   4) DEFAULT_MODEL (только если /api/tags недоступен/пуст).
     *
     * Если явно заданная модель (флаг или DEFAULT_MODEL) не найдена —
     * печатаем предупреждение и берём первую доступную.
     */
    private static String chooseModel(List<String> installed) {
        String explicit = System.getProperty("ollama.model");
        boolean hasExplicit = explicit != null && !explicit.isBlank();
        String explicitName = hasExplicit ? explicit.trim() : null;

        // /api/tags недоступен — проверить нечем, отдаём как есть.
        if (installed.isEmpty()) {
            String fallback = hasExplicit ? explicitName : DEFAULT_MODEL;
            System.out.println("[Main] /api/tags пуст или недоступен — "
                    + "используем \"" + fallback + "\" без проверки");
            return fallback;
        }

        // 1) явный флаг
        if (hasExplicit) {
            if (installed.contains(explicitName)) {
                return explicitName;
            }
            String first = installed.get(0);
            System.out.println("[Main] WARNING: -Dollama.model=\"" + explicitName
                    + "\" не найден в /api/tags. Доступные: " + installed);
            System.out.println("[Main]          берём первую доступную: \"" + first + "\"");
            return first;
        }

        // 2) DEFAULT_MODEL
        if (installed.contains(DEFAULT_MODEL)) {
            return DEFAULT_MODEL;
        }
        String first = installed.get(0);
        System.out.println("[Main] WARNING: DEFAULT_MODEL=\"" + DEFAULT_MODEL
                + "\" не найден в /api/tags. Доступные: " + installed);
        System.out.println("[Main]          берём первую доступную: \"" + first + "\"");
        return first;
    }

    /**
     * Возвращает имена моделей, установленных на Ollama (поле "name" из /api/tags).
     * Если /api/tags недоступен — печатает ошибку и возвращает пустой список.
     */
    private static List<String> listInstalledModels() {
        List<String> names = new ArrayList<>();
        try {
            JSONObject tags = OllamaClient.tags();
            JSONArray models = tags.optJSONArray("models");
            if (models == null || models.length() == 0) {
                System.out.println("[Main] Ollama: моделей не найдено (пустой /api/tags)");
                System.out.println("[Main] подсказка: `ollama pull llama3.1` на сервере "
                        + OLLAMA_BASE_URL);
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
            System.out.println("[Main] проверьте, что Ollama запущен: " + OLLAMA_BASE_URL);
        }
        return names;
    }

    /**
     * Имя модели для запросов /api/chat. Возвращает уже выбранную при старте
     * модель (cachedModel) — никаких повторных запросов в /api/tags.
     */
    public static String resolveModelName() {
        if (cachedModel != null) return cachedModel;
        cachedModel = DEFAULT_MODEL;
        return cachedModel;
    }
}