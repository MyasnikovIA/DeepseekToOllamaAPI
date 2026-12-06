Из кода видно, что прокси предоставляет **две параллельные API-поверхности** к одному и тому же бэкенду Ollama. Различаются они форматом запроса/ответа и SSE-протоколом.

## 1. Anthropic API (старый режим)

Регистрируется в `AnthropicRouter`:

- `POST /anthropic/v1/messages` — `AnthropicMessagesHandler`
- `POST /anthropic/v1/files` — `AnthropicFilesHandler` (загрузка файлов в in-memory `FileRegistry`)
- `GET  /anthropic/v1/models` — `AnthropicModelListHandler`
- `GET  /models`, `GET /v1/models` — `AnthropicModelsHandler`

Формат:
- Сообщения — в стиле Anthropic Messages: `system` отдельным полем, `content` может быть массивом блоков (`text`, `image`, `document` с `source.file_id`), поддержка `thinking` (`{"type":"enabled"}`).
- Ответ — поток SSE с событиями `message_start`, `content_block_start`, `content_block_delta` (`text_delta`/`thinking_delta`), `content_block_stop`, `message_delta`, `message_stop`, `ping`, `error`.
- `usage` отдаётся в анthropic-формате (`input_tokens`, `output_tokens`, `cache_*`).
- Файлы: сначала загружаются через `POST /anthropic/v1/files` (multipart), затем на них ссылаются как `file_id` в контенте.

## 2. OpenAI Chat Completions (новый режим, «Hermes llm-pi-ai»)

Регистрируется в `AnthropicRouter`:

- `POST /v1/chat/completions` — `OpenAIChatHandler`
- `POST /chat/completions` — то же самое

Формат:
- Запрос — стандартный OpenAI: `messages[]` с `role`/`content` (строка или массив `{type:"text", text}`), `tools[]` с `type:"function"` и `parameters` (санитизируются перед отправкой в Ollama), `think` (boolean).
- Ответ — поток SSE в OpenAI-формате: чанки `data: {"id":"chatcmpl-…","object":"chat.completion.chunk","choices":[{"delta":{"content":"…"},"finish_reason":null}]}`, терминатор `data: [DONE]`.
- В `SseWriter` выбор формата управляется `ThreadLocal<Boolean> isOpenAI`: `setOpenAIMode(true)` переключает `event()`, `textDelta()`, `finish()`, `fail()` и `ping()` на OpenAI-совместимый вывод.
- Файлы напрямую не поддерживаются (нет `files`-эндпоинта) — контент передаётся через `messages`.

## Общая инфраструктура (используется обоими режимами)

- `Http.gate()` + `Auth` — общий preflight/авторизация (`x-api-key` приоритетнее `Authorization: Bearer`).
- `FetchOrchestrator` — единый цикл «ответ LLM → разбор `[FETCH]`/tool-call → подмешивание контекста → повторный запрос».
- `CommandRouter` — перехват пользовательских команд (`help`, `cd:`, `sh:`, `log:`, `macro:`, …) и экспандеров (`read:`, `readdir:`, `curl:`, `exec:`, `show:`, `grep:`).
- `OllamaClient.chatStream()` — один и тот же NDJSON-стрим к `/api/chat` Ollama для обоих режимов; разница только в том, как `SseWriter` кодирует чанки для клиента.
- `SystemPrompt.withFetchProtocol()` — один и тот же [FETCH-PROTOCOL] / [SYSTEM INSTRUCTION: TOOL MODE] вставляется в system-сообщение (в Anthropic — в поле `system`/первый `system`-месседж, в OpenAI — в первый `system`-месседж).

Коротко: **Anthropic-режим** — «богатый» API с файлами, thinking-блоками и нативным анthropic-SSE; **OpenAI-режим** — совместимость с любым OpenAI-клиентом (Hermes и др.) через `/v1/chat/completions`, с tools и `[DONE]`-терминатором. Оба режима ходят в один и тот же Ollama и делят оркестратор, команды и экспандеры.