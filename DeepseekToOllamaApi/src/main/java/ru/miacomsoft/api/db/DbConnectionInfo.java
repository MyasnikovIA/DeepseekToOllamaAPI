package ru.miacomsoft.api.db;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Описание одного именованного подключения к БД.
 * Поддерживает как стандартные JDBC URL (jdbc:...), так и URI-форматы
 * (oci8://, postgres://, mysql://), которые автоматически конвертируются в JDBC.
 */
public final class DbConnectionInfo {

    // Регулярное выражение для разбора URI формата scheme://user:pass@host:port/db
    private static final Pattern URI_PATTERN = Pattern.compile(
            "^(?<scheme>[a-zA-Z0-9]+)://(?:(?<user>[^:]+):(?<pass>[^@]+)@)?(?<host>[^/:]+)(?::(?<port>\\d+))?/(?<db>[^?:]+)(?::(?<extra>[a-zA-Z]+))?.*$"
    );

    public final String name;
    public final String type;
    public final String url;
    public final String user;
    public final String password;
    public final String source;

    public DbConnectionInfo(String name, String type, String url, String user, String password) {
        this(name, type, url, user, password, "");
    }

    public DbConnectionInfo(String name, String type, String url, String user, String password, String source) {
        this.name = name == null ? "" : name.trim();
        this.source = source == null ? "" : source.trim();

        // Парсим URL и извлекаем возможные логин/пароль
        String[] parsed = parseRawUrl(url, user, password, type);
        this.url = parsed[0];
        this.user = parsed[1];
        this.password = parsed[2];
        this.type = parsed[3];
    }

    public boolean isValid() {
        return !name.isBlank() && !url.isBlank();
    }

    public String effectiveType() {
        if (!type.isEmpty()) return type;
        String u = url.toLowerCase(Locale.ROOT);
        if (u.startsWith("jdbc:oracle")) return "oracle";
        if (u.startsWith("jdbc:postgresql")) return "postgresql";
        if (u.startsWith("jdbc:sqlite")) return "sqlite";
        return "unknown";
    }

    @Override
    public String toString() {
        return "DbConnectionInfo{name='" + name + "', type='" + effectiveType()
                + "', url='" + url + "', user='" + user + "', password="
                + (password.isEmpty() ? "<none>" : "<set>")
                + ", source='" + source + "'" + '}';
    }

    // ============================================================
    //  Парсер URL (JDBC и URI-форматов)
    // ============================================================

    private static String[] parseRawUrl(String rawUrl, String user, String pass, String type) {
        String u = user == null ? "" : user;
        String p = pass == null ? "" : pass;
        String t = type == null ? "" : type.trim().toLowerCase(Locale.ROOT);

        if (rawUrl == null || rawUrl.isBlank()) {
            return new String[]{"", u, p, t};
        }

        String trimmed = rawUrl.trim();

        // Если это уже готовый JDBC URL — возвращаем как есть
        if (trimmed.toLowerCase(Locale.ROOT).startsWith("jdbc:")) {
            return new String[]{trimmed, u, p, t};
        }

        // Пытаемся разобрать URI (oci8://user:pass@host/db)
        Matcher m = URI_PATTERN.matcher(trimmed);
        if (m.matches()) {
            String scheme = m.group("scheme").toLowerCase(Locale.ROOT);
            String rawUser = m.group("user") != null ? m.group("user") : u;
            String rawPass = m.group("pass") != null ? m.group("pass") : p;
            String host = m.group("host");
            String portStr = m.group("port");
            String db = m.group("db");

            switch (scheme) {
                case "oci8":
                case "oracle":
                    String port = portStr != null ? portStr : "1521";
                    return new String[]{"jdbc:oracle:thin:@//" + host + ":" + port + "/" + db, rawUser, rawPass, t.isEmpty() ? "oracle" : t};
                case "pgsql":
                case "postgres":
                case "postgresql":
                    port = portStr != null ? portStr : "5432";
                    return new String[]{"jdbc:postgresql://" + host + ":" + port + "/" + db, rawUser, rawPass, t.isEmpty() ? "postgresql" : t};
                case "mysql":
                    port = portStr != null ? portStr : "3306";
                    return new String[]{"jdbc:mysql://" + host + ":" + port + "/" + db, rawUser, rawPass, t.isEmpty() ? "mysql" : t};
                case "sqlite":
                    return new String[]{"jdbc:sqlite:" + db, rawUser, rawPass, t.isEmpty() ? "sqlite" : t};
            }
        }

        // Если не распознали — возвращаем как есть, вдруг это просто имя файла для SQLite
        return new String[]{trimmed, u, p, t};
    }
}