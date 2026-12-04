package ru.miacomsoft.api;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Конфигурация прокси. Загружается один раз при старте из config.json.
 *
 * Порядок поиска файла:
 *   1) -Dconfig=<path>       — явный путь через системное свойство
 *   2) args[]                — первый не-флаговый аргумент как путь
 *   3) <jar-dir>/config.json — рядом с приложением
 *   4) ./config.json         — рабочий каталог
 *   5) если файла нет нигде — создаётся со значениями по умолчанию
 *      и сразу применяется.
 *
 * В файле допускаются комментарии // … и /* … *\/ — они вырезаются
 * перед парсингом JSON (см. stripComments).
 */
public final class AppConfig {

    public static final int    DEFAULT_PORT       = 8082;
    public static final String DEFAULT_OLLAMA_URL = "http://192.168.15.126:11434";
    public static final String DEFAULT_MODEL      = "deepseek-r1:8b";

    private static volatile AppConfig current = defaults();

    public final int          port;
    public final String       ollamaUrl;
    public final String       model;
    public final List<String> apiKeys;
    /** Путь к загруженному файлу или null, если используются встроенные значения. */
    public final String       sourcePath;

    private AppConfig(int port, String ollamaUrl, String model,
                      List<String> apiKeys, String sourcePath) {
        this.port = port;
        this.ollamaUrl = ollamaUrl;
        this.model = model;
        this.apiKeys = apiKeys;
        this.sourcePath = sourcePath;
    }

    public static AppConfig current() { return current; }

    public static void set(AppConfig cfg) {
        if (cfg != null) current = cfg;
    }

    public static AppConfig defaults() {
        return new AppConfig(
                DEFAULT_PORT, DEFAULT_OLLAMA_URL, DEFAULT_MODEL,
                Collections.emptyList(), null);
    }

    public static AppConfig load(String[] args) {
        // 1) Явный путь из -Dconfig или первого не-флагового аргумента.
        Path explicit = explicitPath(args);
        if (explicit != null) {
            // Явно указанный файл должен существовать — иначе ошибка.
            return parseFile(explicit, /* required */ true);
        }

        // 2) Файл рядом с JAR.
        Path jarConfig = jarDir().resolve("config.json");
        if (Files.isRegularFile(jarConfig)) {
            return parseFile(jarConfig, false);
        }

        // 3) Файл в рабочем каталоге.
        Path cwdConfig = Paths.get("config.json");
        if (Files.isRegularFile(cwdConfig)) {
            return parseFile(cwdConfig, false);
        }

        // 4) Файла нет нигде — создаём по умолчанию и сразу применяем.
        return createAndLoadDefault();
    }

    /**
     * Создаёт config.json со значениями по умолчанию и сразу читает его.
     * Если создать не удалось (нет прав, read-only FS) — возвращает
     * встроенные значения и пишет WARN в лог.
     */
    private static AppConfig createAndLoadDefault() {
        Path target = chooseDefaultPath();
        Path abs = target.toAbsolutePath();
        try {
            Path parent = abs.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(target, defaultConfigContent(), StandardCharsets.UTF_8);
            System.out.println("[Config] файл не найден — создан по умолчанию: " + abs);
        } catch (IOException e) {
            System.out.println("[Config] WARN: не удалось создать " + abs
                    + ": " + e.getMessage() + " — используются встроенные значения");
            return defaults();
        }
        return parseFile(target, /* required */ false);
    }

    private static Path explicitPath(String[] args) {
        String sysProp = System.getProperty("config");
        if (sysProp != null && !sysProp.isBlank()) {
            return Paths.get(sysProp.trim());
        }
        if (args != null && args.length > 0) {
            for (String a : args) {
                if (a == null || a.isBlank()) continue;
                // Флаги (-D..., --flag, -v) не являются путём.
                if (a.startsWith("-")) continue;
                return Paths.get(a);
            }
        }
        return null;
    }

    /**
     * Куда создавать config.json, если его нет:
     *   - рядом с JAR;
     *   - при запуске из IDE (target/classes|build/classes) —
     *     в рабочем каталоге (корень проекта).
     */
    private static Path chooseDefaultPath() {
        Path jar = jarDir();
        String name = jar.getFileName() == null ? "" : jar.getFileName().toString();
        if ("classes".equals(name) || "test-classes".equals(name)) {
            return Paths.get("config.json");
        }
        return jar.resolve("config.json");
    }

    private static String defaultConfigContent() {
        return "{\n"
                + "  // Порт прослушивания (1-65535). Некорректное → " + DEFAULT_PORT + ".\n"
                + "  \"port\": " + DEFAULT_PORT + ",\n"
                + "\n"
                + "  // Базовый URL Ollama (без завершающего слэша).\n"
                + "  \"ollama_url\": \"" + DEFAULT_OLLAMA_URL + "\",\n"
                + "\n"
                + "  // Предпочтительная модель. Если её нет в /api/tags —\n"
                + "  // берётся DEFAULT_MODEL, иначе первая доступная.\n"
                + "  \"model\": \"" + DEFAULT_MODEL + "\",\n"
                + "\n"
                + "  // Допустимые API-ключи (x-api-key или Authorization: Bearer).\n"
                + "  // Пустой массив = принимать любой непустой ключ.\n"
                + "  \"api_keys\": []\n"
                + "}\n";
    }

    private static AppConfig parseFile(Path path, boolean required) {
        try {
            String text = Files.readString(path, StandardCharsets.UTF_8);
            String clean = stripComments(text);
            JSONObject o = new JSONObject(clean);

            int port = o.optInt("port", DEFAULT_PORT);
            if (port <= 0 || port > 65535) {
                System.out.println("[Config] некорректный порт " + port
                        + " — берём " + DEFAULT_PORT);
                port = DEFAULT_PORT;
            }

            String ollamaUrl = o.optString("ollama_url", DEFAULT_OLLAMA_URL).trim();
            if (ollamaUrl.isEmpty()) ollamaUrl = DEFAULT_OLLAMA_URL;
            while (ollamaUrl.endsWith("/")) {
                ollamaUrl = ollamaUrl.substring(0, ollamaUrl.length() - 1);
            }

            String model = o.optString("model", DEFAULT_MODEL).trim();
            if (model.isEmpty()) model = DEFAULT_MODEL;

            List<String> apiKeys = new ArrayList<>();
            JSONArray arr = o.optJSONArray("api_keys");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    String k = arr.optString(i, "").trim();
                    if (!k.isEmpty()) apiKeys.add(k);
                }
            }

            System.out.println("[Config] loaded: " + path.toAbsolutePath());
            return new AppConfig(
                    port, ollamaUrl, model,
                    Collections.unmodifiableList(apiKeys),
                    path.toAbsolutePath().toString());
        } catch (IOException | RuntimeException e) {
            if (required) {
                System.out.println("[Config] FATAL: не удалось прочитать "
                        + path + ": " + e.getMessage());
                throw new RuntimeException("cannot load config: " + path, e);
            }
            System.out.println("[Config] WARN: " + path + " не прочитан ("
                    + e.getMessage() + ") — используются встроенные значения");
            return defaults();
        }
    }

    // ============================================================
    //  Удаление комментариев // и /* … *\/ перед JSON-парсингом
    // ============================================================

    static String stripComments(String text) {
        if (text == null || text.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(text.length());
        int n = text.length();
        int i = 0;
        while (i < n) {
            char c = text.charAt(i);

            // JSON-строка: копируем как есть, с учётом \escape
            if (c == '"') {
                sb.append(c);
                i++;
                while (i < n) {
                    char ch = text.charAt(i);
                    sb.append(ch);
                    i++;
                    if (ch == '\\' && i < n) {
                        sb.append(text.charAt(i));
                        i++;
                        continue;
                    }
                    if (ch == '"') break;
                }
                continue;
            }

            if (c == '/' && i + 1 < n) {
                char next = text.charAt(i + 1);
                if (next == '/') {
                    i += 2;
                    while (i < n && text.charAt(i) != '\n') i++;
                    if (i < n) { sb.append('\n'); i++; }
                    continue;
                }
                if (next == '*') {
                    i += 2;
                    while (i + 1 < n
                            && !(text.charAt(i) == '*' && text.charAt(i + 1) == '/')) {
                        i++;
                    }
                    i = Math.min(i + 2, n);
                    sb.append(' ');
                    continue;
                }
            }

            sb.append(c);
            i++;
        }
        return sb.toString();
    }

    private static Path jarDir() {
        try {
            Path p = Paths.get(AppConfig.class.getProtectionDomain()
                    .getCodeSource().getLocation().toURI());
            return Files.isDirectory(p) ? p : p.getParent();
        } catch (Exception e) {
            return Paths.get(".");
        }
    }

    @Override
    public String toString() {
        return "AppConfig{port=" + port
                + ", ollamaUrl='" + ollamaUrl + '\''
                + ", model='" + model + '\''
                + ", apiKeys=" + apiKeys.size()
                + ", source=" + (sourcePath == null ? "<defaults>" : sourcePath)
                + '}';
    }
}