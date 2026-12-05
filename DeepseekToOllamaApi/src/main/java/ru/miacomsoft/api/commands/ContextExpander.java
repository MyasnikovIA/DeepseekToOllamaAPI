package ru.miacomsoft.api.commands;

import java.io.IOException;

/**
 * Команда-экспандер: читает внешний контент (файл, каталог, ...)
 * и возвращает текст, который будет ПРЕДВАРИТЕЛЬНО добавлен к сообщению
 * пользователя перед отправкой в Ollama.
 *
 * В отличие от {@link Command}, экспандер НЕ завершает запрос — после
 * подстановки контента запрос идёт в LLM обычным путём.
 */
public interface ContextExpander {

    /** true, если ввод (обрезанный) является экспандером. */
    boolean matches(String input);

    /**
     * Возвращает блок контента для подстановки в сообщение.
     * При ошибке бросает IOException — вызывающий код отдаст пользователю
     * сообщение об ошибке, не дойдя до LLM.
     */
    String expand(String input) throws IOException;

    String getName();

    String getDescription();
}