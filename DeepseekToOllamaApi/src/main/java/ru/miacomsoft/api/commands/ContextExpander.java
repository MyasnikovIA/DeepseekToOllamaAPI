package ru.miacomsoft.api.commands;

import java.io.IOException;

/**
 * Команда-экспандер: читает внешний контент (файл, каталог, URL, вывод
 * shell-команды, ...) и возвращает текст, который будет предварительно
 * добавлен к сообщению пользователя перед отправкой в Ollama.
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

    /**
     * true, если LLM разрешено вызывать этот экспандер через [FETCH]-директиву.
     * Пользователь всегда может вызвать экспандер вручную.
     *
     * По умолчанию true; ExecCommand переопределяет, возвращая
     * AppConfig.allowLlmExec — это даёт независимый рубильник для
     * shell-выполнения, инициированного LLM.
     */
    default boolean allowedForLlm() {
        return true;
    }
}