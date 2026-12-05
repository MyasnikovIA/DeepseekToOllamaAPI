package ru.miacomsoft.api.commands;

import com.sun.net.httpserver.HttpExchange;

import java.io.IOException;
import java.util.List;

/**
 * Центральный реестр команд и точка перехвата.
 *
 * Чтобы добавить новую команду:
 *   1) реализуйте {@link Command};
 *   2) добавьте её экземпляр в {@link #COMMANDS}.
 *
 * HelpCommand увидит новую команду автоматически — таблица помощи
 * генерируется из {@link #getCommands()}.
 *
 * Порядок в списке важен только для команд с перекрывающимися префиксами.
 * Все текущие префиксы (help, sh:/cmd:, url:, model:, file:, sys:, macro:)
 * уникальны, поэтому порядок не влияет на маршрутизацию.
 */
public final class CommandRouter {

    private static final List<Command> COMMANDS = List.of(
            new HelpCommand(),
            new ShCommand(),
            new UrlCommand(),
            new ModelCommand(),
            new FileCommand(),
            new SysCommand(),
            new MacroCommand()      // ← новое
    );

    private CommandRouter() {}

    /**
     * Если ввод — команда, выполняет её и возвращает true.
     * Иначе возвращает false (запрос пойдёт в Ollama как обычный чат).
     *
     * Используется также внутри MacroCommand для раскрытия значения
     * макроса как команды — поэтому метод должен быть стабильным
     * к повторному входу (см. ThreadLocal-счётчик в MacroCommand).
     */
    public static boolean tryExecute(HttpExchange ex, String lastUserText) throws IOException {
        if (lastUserText == null) return false;
        String trimmed = lastUserText.trim();
        if (trimmed.isEmpty()) return false;
        for (Command cmd : COMMANDS) {
            if (cmd.matches(trimmed)) {
                cmd.execute(ex, trimmed);
                return true;
            }
        }
        return false;
    }

    /** Список всех зарегистрированных команд — используется HelpCommand. */
    public static List<Command> getCommands() {
        return COMMANDS;
    }
}