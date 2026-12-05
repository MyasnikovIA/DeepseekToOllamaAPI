package ru.miacomsoft.api.commands;

import ru.miacomsoft.api.CommandExecutor;

import java.io.IOException;

/**
 * Команда-экспандер: читает внешний контент (файл, каталог, URL, вывод
 * shell-команды, ...) и возвращает текст, который будет предварительно
 * добавлен к сообщению пользователя перед отправкой в Ollama.
 *
 * В отличие от {@link Command}, экспандер НЕ завершает запрос — после
 * подстановки контента запрос идёт в LLM обычным путём.
 *
 * Два режима видимости:
 *
 *   visibleToUser()=false (read:, readdir:, curl:)
 *       → результат идёт только в контекст LLM; пользователь видит
 *         лишь строку "✅ Got N chars" в прогрессе Refinement.
 *
 *   visibleToUser()=true (exec:, show:)
 *       → пользовательский ввод И [FETCH]-директива стримят вывод
 *         в чат-ответ (через expandAndDisplay → sink), а в контекст
 *         LLM попадает структурированный блок с метаданными.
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

    /**
     * true — вывод должен стримиться в чат-ответ пользователю (в дополнение
     * к записи в контекст LLM). Переопределяется в ExecCommand и ShowCommand.
     * read:/readdir:/curl: остаются false — они грузят контент «в хранилище»,
     * не показывая его пользователю отдельно.
     */
    default boolean visibleToUser() {
        return false;
    }

    /**
     * Расширенная форма expand для случаев, когда нужно стримить вывод
     * пользователю.
     *
     *   - если visibleToUser()=false или sink=null → делегирует expand(input),
     *     ничего не стримя (текущее поведение read:/readdir:/curl:);
     *   - если visibleToUser()=true и sink != null → реализация стримит
     *     «человекочитаемое» представление через sink.onOutput(...) по мере
     *     готовности, и возвращает структурированный блок для LLM.
     *
     * Именно этот метод вызывают:
     *   - handler'ы (после sse.startMessage) — при пользовательском вводе
     *     exec:/show: вывод сразу виден в чате, а в LLM попадает блок;
     *   - FetchOrchestrator — при [FETCH] exec:/show: в ответе LLM.
     */
    default String expandAndDisplay(String input, CommandExecutor.OutputCallback sink) throws IOException {
        if (!visibleToUser() || sink == null) {
            return expand(input);
        }
        String result = expand(input);
        sink.onOutput(result);
        return result;
    }
}