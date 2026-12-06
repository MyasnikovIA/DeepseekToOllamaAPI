package ru.miacomsoft.api.core;

/**
 * Описание именованного каталога.
 * Например: name="web", path="C:\AppServ\www".
 * Используется для безопасного создания файлов LLM в конкретных местах.
 */
public final class DirectoryInfo {
    public final String name;
    public final String path;
    public final String source; // "config" | "memory" | "runtime"

    public DirectoryInfo(String name, String path, String source) {
        this.name = name == null ? "" : name.trim();
        this.path = path == null ? "" : path.trim();
        this.source = source == null ? "" : source.trim();
    }

    public boolean isValid() {
        return !name.isBlank() && !path.isBlank();
    }

    @Override
    public String toString() {
        return "DirectoryInfo{name='" + name + "', path='" + path + "', source='" + source + "'}";
    }
}