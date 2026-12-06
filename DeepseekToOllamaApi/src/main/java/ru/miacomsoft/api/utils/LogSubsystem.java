package ru.miacomsoft.api.utils;

/**
 * Подсистемы, для которых можно независимо управлять уровнем логирования
 * через команду "log:" (см. LogCommand).
 *
 * Порядок перечисления определяет порядок в "log: list".
 */
public enum LogSubsystem {
    MSG,       // AnthropicMessagesHandler — обычный чат
    FILES,     // AnthropicFilesHandler + FileRegistry
    CMD,       // CommandExecutor
    URL,       // UrlFetcher
    EMBED,     // режим эмбеддингов
    RUNTIME,   // RuntimeState (модель, макросы)
    OLLAMA,    // OllamaClient (запросы к Ollama)
    CONFIG,    // AppConfig (стартовая загрузка)
    MACRO,     // MacroCommand
    SERVER     // Main / стартовая диагностика
}