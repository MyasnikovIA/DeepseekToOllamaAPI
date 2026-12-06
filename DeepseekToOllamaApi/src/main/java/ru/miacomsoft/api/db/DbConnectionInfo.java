package ru.miacomsoft.api.db;

/**
 * Описание одного именованного подключения к БД.
 * Загружается из config.json → "db_connections": [ {name, type, url, user, password}, ... ]
 * либо из долговременной памяти (category="db_connection"),
 * либо добавляется в runtime через команду "db: add ...".
 *
 * Поле type необязательно: если пусто — тип определяется по URL.
 * Поле source информационное: "config" | "memory" | "runtime" | "".
 */
public final class DbConnectionInfo {

    public final String name;      // произвольное имя, по нему ссылаются sql:<name> ...
    public final String type;      // oracle | postgresql | sqlite | ""
    public final String url;       // JDBC URL
    public final String user;      // может быть пустым
    public final String password;  // может быть пустым
    public final String source;    // "config" | "memory" | "runtime" | ""

    public DbConnectionInfo(String name, String type, String url, String user, String password) {
        this(name, type, url, user, password, "");
    }

    public DbConnectionInfo(String name, String type, String url, String user, String password, String source) {
        this.name = name == null ? "" : name.trim();
        this.type = type == null ? "" : type.trim().toLowerCase();
        this.url = url == null ? "" : url.trim();
        this.user = user == null ? "" : user;
        this.password = password == null ? "" : password;
        this.source = source == null ? "" : source.trim();
    }

    public boolean isValid() {
        return !name.isBlank() && !url.isBlank();
    }

    /** Тип, определённый либо из поля type, либо из префикса URL. */
    public String effectiveType() {
        if (!type.isEmpty()) return type;
        String u = url.toLowerCase();
        if (u.startsWith("jdbc:oracle")) return "oracle";
        if (u.startsWith("jdbc:postgresql")) return "postgresql";
        if (u.startsWith("jdbc:sqlite")) return "sqlite";
        return "unknown";
    }

    /** Маскированный вид для вывода пользователю: password скрыт. */
    @Override
    public String toString() {
        return "DbConnectionInfo{name='" + name + "', type='" + effectiveType()
                + "', url='" + url + "', user='" + user + "', password="
                + (password.isEmpty() ? "<none>" : "<set>")
                + ", source='" + source + "'" + '}';
    }
}