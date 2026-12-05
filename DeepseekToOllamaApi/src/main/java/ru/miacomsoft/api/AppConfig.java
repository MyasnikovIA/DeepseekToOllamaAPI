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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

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

    /** Включён ли reasoning по умолчанию (Ollama ≥ 0.5.1, поле "think"). */
    public static final boolean DEFAULT_THINK     = true;

    /** Максимальный объём памяти (в МБ) для хранения загруженных файлов (по умолчанию 256 МБ). */
    public static final long DEFAULT_MAX_FILE_STORAGE_MB = 256L;

    /**
     * Расширения, которые по умолчанию инлайнятся в content при отправке
     * документа в Ollama. Пользователь может переопределить это поле
     * в config.json через "inline_extensions".
     */
    public static final Set<String> DEFAULT_INLINE_EXTENSIONS = Set.of(
            "java", "kt", "kts", "ts", "tsx", "js", "jsx", "mjs",
            "py", "py3", "rb", "go", "rs", "c", "cpp", "cxx", "cc", "h", "hpp", "hh",
            "cs", "php", "swift", "scala", "sh", "bash", "zsh",
            "txt", "md", "markdown", "csv", "tsv", "log",
            "json", "xml", "yaml", "yml", "ini", "toml", "conf", "frm", "dfrm", "mod",
            "html", "htm", "css", "scss", "less", "sql", "properties"
    );

    private static volatile AppConfig current = defaults();

    public final int          port;
    public final String       ollamaUrl;
    public final String       model;
    public final List<String> apiKeys;
    /** Расширения без точки в нижнем регистре; пустое множество = не инлайнить ничего. */
    public final Set<String>  inlineExtensions;
    /** Разрешает reasoning-моделям думать (Ollama "think"). */
    public final boolean      think;
    /** Максимальный объём памяти (в байтах) для хранения всех файлов. */
    public final long         maxFileStorageBytes;
    /** Путь к загруженному файлу или null, если используются встроенные значения. */
    public final String       sourcePath;

    private AppConfig(int port, String ollamaUrl, String model,
                      List<String> apiKeys, Set<String> inlineExtensions,
                      boolean think, long maxFileStorageBytes, String sourcePath) {
        this.port = port;
        this.ollamaUrl = ollamaUrl;
        this.model = model;
        this.apiKeys = apiKeys;
        this.inlineExtensions = inlineExtensions;
        this.think = think;
        this.maxFileStorageBytes = maxFileStorageBytes;
        this.sourcePath = sourcePath;
    }

    public static AppConfig current() { return current; }

    public static void set(AppConfig cfg) {
        if (cfg != null) current = cfg;
    }

    public static AppConfig defaults() {
        return new AppConfig(
                DEFAULT_PORT, DEFAULT_OLLAMA_URL, DEFAULT_MODEL,
                Collections.emptyList(),
                Collections.unmodifiableSet(new LinkedHashSet<>(DEFAULT_INLINE_EXTENSIONS)),
                DEFAULT_THINK,
                DEFAULT_MAX_FILE_STORAGE_MB * 1024 * 1024,
                null);
    }

    public static AppConfig load(String[] args) {
        Path explicit = explicitPath(args);
        if (explicit != null) {
            return parseFile(explicit, /* required */ true);
        }
        Path jarConfig = jarDir().resolve("config.json");
        if (Files.isRegularFile(jarConfig)) {
            return parseFile(jarConfig, false);
        }
        Path cwdConfig = Paths.get("config.json");
        if (Files.isRegularFile(cwdConfig)) {
            return parseFile(cwdConfig, false);
        }
        return createAndLoadDefault();
    }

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
                if (a.startsWith("-")) continue;
                return Paths.get(a);
            }
        }
        return null;
    }

    private static Path chooseDefaultPath() {
        Path jar = jarDir();
        String name = jar.getFileName() == null ? "" : jar.getFileName().toString();
        if ("classes".equals(name) || "test-classes".equals(name)) {
            return Paths.get("config.json");
        }
        return jar.resolve("config.json");
    }

    private static String defaultConfigContent() {
        StringBuilder exts = new StringBuilder();
        List<String> ordered = new ArrayList<>(DEFAULT_INLINE_EXTENSIONS);
        Collections.sort(ordered);
        for (int i = 0; i < ordered.size(); i++) {
            if (i > 0) exts.append(", ");
            exts.append('"').append(ordered.get(i)).append('"');
            if (i > 0 && i % 8 == 0) exts.append("\n    ");
        }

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
                + "  \"api_keys\": [],\n"
                + "\n"
                + "  // Разрешить reasoning-моделям (deepseek-r1, qwq, …) думать.\n"
                + "  // Если false — Ollama получит \"think\": false и не будет\n"
                + "  // генерировать блоки рассуждений.\n"
                + "  \"think\": " + DEFAULT_THINK + ",\n"
                + "\n"
                + "  // Лимит оперативной памяти (в МБ) для хранения загруженных файлов.\n"
                + "  // Если суммарный объём файлов превысит лимит, новые загрузки\n"
                + "  // будут отклоняться с ошибкой 507.\n"
                + "  \"max_file_storage_mb\": " + DEFAULT_MAX_FILE_STORAGE_MB + ",\n"
                + "\n"
                + "  // Расширения (без точки), содержимое которых инлайнится\n"
                + "  // в content при отправке document-вложения в Ollama.\n"
                + "  //   []       — не инлайнить ничего (только имя файла маркером)\n"
                + "  //   [" + exts + "]\n"
                + "  //   [\"*\"]    — инлайнить любой файл как UTF-8\n"
                + "  \"inline_extensions\": [\n"
                + "    " + exts + "\n"
                + "  ]\n"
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

            Set<String> inlineExt = new LinkedHashSet<>();
            if (o.has("inline_extensions")) {
                JSONArray extArr = o.optJSONArray("inline_extensions");
                if (extArr != null) {
                    for (int i = 0; i < extArr.length(); i++) {
                        String e = extArr.optString(i, "").trim().toLowerCase(Locale.ROOT);
                        while (e.startsWith(".")) e = e.substring(1);
                        if (!e.isEmpty()) inlineExt.add(e);
                    }
                }
                System.out.println("[Config] inline_extensions: задано явно, "
                        + inlineExt.size() + " шт.");
            } else {
                inlineExt.addAll(DEFAULT_INLINE_EXTENSIONS);
                System.out.println("[Config] inline_extensions: не задано — "
                        + "используются значения по умолчанию (" + inlineExt.size() + " шт.)");
            }

            boolean think = o.optBoolean("think", DEFAULT_THINK);

            long maxStorageMb = o.optLong("max_file_storage_mb", DEFAULT_MAX_FILE_STORAGE_MB);
            if (maxStorageMb <= 0) {
                System.out.println("[Config] некорректный max_file_storage_mb " + maxStorageMb
                        + " — берём " + DEFAULT_MAX_FILE_STORAGE_MB);
                maxStorageMb = DEFAULT_MAX_FILE_STORAGE_MB;
            }
            long maxFileStorageBytes = maxStorageMb * 1024 * 1024;

            System.out.println("[Config] think: " + think
                    + (o.has("think") ? " (явно)" : " (по умолчанию)"));
            System.out.println("[Config] max_file_storage_mb: " + maxStorageMb
                    + (o.has("max_file_storage_mb") ? " (явно)" : " (по умолчанию)"));
            System.out.println("[Config] loaded: " + path.toAbsolutePath());

            return new AppConfig(
                    port, ollamaUrl, model,
                    Collections.unmodifiableList(apiKeys),
                    Collections.unmodifiableSet(inlineExt),
                    think,
                    maxFileStorageBytes,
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
                + ", inlineExtensions=" + inlineExtensions.size()
                + ", think=" + think
                + ", maxFileStorageMb=" + (maxFileStorageBytes / 1024 / 1024)
                + ", source=" + (sourcePath == null ? "<defaults>" : sourcePath)
                + '}';
    }
}