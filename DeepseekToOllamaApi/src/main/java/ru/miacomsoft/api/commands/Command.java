package ru.miacomsoft.api.commands;

import com.sun.net.httpserver.HttpExchange;

import java.io.IOException;

/**
 * Одна команда, перехватываемая до отправки в Ollama.
 * Реализации регистрируются в CommandRouter.
 */
public interface Command {

    /** true, если ввод (обрезанный по краям) соответствует этой команде. */
    boolean matches(String input);

    /** Выполняет команду и отправляет SSE-ответ клиенту. */
    void execute(HttpExchange ex, String input) throws IOException;

    /** Как показывать команду в help: например "model: <name>". */
    String getName();

    /** Краткое описание для help-таблицы. */
    String getDescription();
}