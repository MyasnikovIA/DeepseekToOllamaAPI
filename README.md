# DeepseekToOllamaAPI
# README.md

```markdown
# chat-demo + DeepSeek→Ollama proxy

Монорепозиторий из двух независимых приложений:

| Каталог               | Что это                                              | Стек              |
| --------------------- | ---------------------------------------------------- | ----------------- |
| `chat-demo/`          | Веб-клиент чата (Anthropic-совместимый API)          | React 18 + TS     |
| `DeepseekToOllamaApi/`| HTTP-прокси: Anthropic Messages API → Ollama `/api/chat` | Java 21       |

Проект 1 умеет работать как с облачным DeepSeek, так и с локальным прокси
из проекта 2. Прокси не требует API Key и не хранит файлы между рестартами.

```
┌────────────────┐   HTTPS/HTTP    ┌──────────────────┐   HTTP    ┌──────────┐
│  chat-demo     │ ──────────────► │ DeepseekToOllama │ ────────► │  Ollama  │
│  (браузер)     │ Anthropic API   │   (Java, :8082)  │ /api/chat │  (:11434)│
└────────────────┘                 └──────────────────┘           └──────────┘
```

---

## Как это работает вместе

1. Пользователь в настройках клиента указывает **API URL**.
   - Для облака: `https://api.deepseek.com`
   - Для локального прокси: `http://127.0.0.1:8082`
2. Клиент шлёт `POST /anthropic/v1/messages` со `stream: true`.
3. Прокси перекладывает запрос в `POST http://<ollama>/api/chat` (NDJSON-стрим)
   и транслирует ответ обратно в SSE-формат Anthropic.
4. Загрузка файлов — `POST /anthropic/v1/files` (multipart), ответ `{id,...}`.
   В проект 1 файлы попадают как `file_id` в блоках `image`/`document`.

> Ограничение: Ollama принимает только изображения (base64 в поле `images[]`).
> PDF/DOCX и прочие документы прокси сохраняет в памяти, но **не передаёт** в
> Ollama — они упоминаются в тексте как `[attached file: name]`.

---

## Проект  — `ChatDemoNodeJS/` (фронтенд)

# Проект ChatDemoNodeJS (веб-клиент чата)

**Что это:** одностраничное React-приложение — полноценный клиент чата с Anthropic-совместимым API (DeepSeek). Работает **полностью в браузере**, без серверной части: все данные (сессии, файлы, настройки) хранятся локально. Один и тот же клиент можно направить как в облачный DeepSeek, так и в локальный прокси (проект 2) — адрес API настраивается прямо в UI.

---

## 🔑 Ключевая возможность: изменяемый источник API

В приложении **нет жёстко прописанного адреса** — пользователь может указать любой Anthropic-совместимый эндпоинт.

### Где это настраивается

**Настройки → Данные → API URL** (`SettingsDialog` → вкладка `data`):

- поле `ApiOriginField` (`components/settings/ApiKeyField.tsx`) — тот самый контрол, который мы добавили рядом с API Key;
- показывает текущий адрес моноширинным шрифтом, по кнопке ✏️ открывается поле ввода;
- сохраняется в `localStorage` под ключом `chat-demo:api-origin`;
- валидация `normalizeApiOrigin()` (`services/settings.ts`):
  - принимает только `http://` и `https://` (если схема не указана — подставляет `https://`);
  - обрезает query-параметры, hash и завершающий `/`;
  - невалидный адрес не сохраняется, показывается ошибка.

### Значение по умолчанию

Если в `localStorage` ничего нет — берётся build-time константа `__API_ORIGIN__` (задаётся в `rspack.config.ts`, обычно `https://api.deepseek.com`). То есть **облако работает из коробки**, а локальный прокси включается одной правкой в настройках.

### Как адрес используется

Все HTTP-вызовы в `services/api/` читают его **в момент запроса** через `getApiOrigin()`:

```ts
// services/api/client.ts
export const getApiOrigin = (): string => useSettings.getState().apiOrigin

// Messages API
`${getApiOrigin()}/anthropic/v1/messages`

// Files API
`${getApiOrigin()}/anthropic/v1/files`

// Проверка ключа
`${getApiOrigin()}/models`

// TTS / ASR (services/api/speech.ts)
`${getApiOrigin()}/v1/tools/tts`
`${getApiOrigin()}/v1/tools/asr`
```

Изменение вступает в силу **без перезагрузки страницы** — со следующего же запроса (отправка сообщения, загрузка файла, проверка ключа). Это позволяет на лету переключаться между облаком и локальной Ollama.

### Типичные значения

| Источник | API URL |
| --- | --- |
| Облако DeepSeek | `https://api.deepseek.com` |
| Локальный прокси (проект 2) | `http://127.0.0.1:8082` |
| Прокси из локальной сети (с телефона) | `http://192.168.x.x:8082` |
| Dev-сервер с проксированием | пусто (используется `__API_ORIGIN__`) |

> API Key обязателен для облака, но проект 2 его не проверяет — подойдёт любая непустая строка. В коде по умолчанию стоит `'local-dev'` (`services/settings.ts` → `apiKey: read(KEYS.apiKey) || 'local-dev'`).

---

## Что делает проект в целом

### 💬 Чат и сообщения
- Markdown-рендер (mdast + micromark) с поддержкой GFM, математики (`micromark-extension-llm-math`) и кастомного парсера.
- Блоки кода с подсветкой через Prism — языки загружаются **лениво** (`services/markdown/highlight.ts`), по умолчанию подключены ~40 популярных.
- Mermaid-диаграммы: стриминг рендерится по мере поступления, ошибки не показываются, пока ответ не закончен.
- KaTeX (включая `mhchem`) — подгружается по требованию через `ensureKatex()`.
- Стриминг ответа: SSE-парсер (`services/api/sse.ts`) → инкрементальное обновление блоков (`services/chat/reply.ts` → `applyEvent`) → throttle-рендер (`useThrottleMarkdownRender`, 2× от времени последнего рендера, максимум 2 с).
- **Ветвление ответов**: regenerate / edit-message создают новые ветки, не затирая старые. Переключение версий — стрелками `BranchSwitcher`, с сохранением позиции скролла (`MessageList`).
- Продолжение генерации (`continueReply`) для ответов, остановленных по `max_tokens` или вручную, — с сохранением thinking-блока.
- Копирование ответа и одиночных блоков, кнопка «прочитать вслух».

### 🤔 Инструменты модели
- **Thinking** (`thinking: enabled`) — отображается отдельной панелью с таймером; блоки `thinking`/`signature` сохраняются в сообщении и (для исторических) не пересылаются обратно.
- **Web search** (`deepseek_web_search`) — режим «умного поиска». В UI показываются:
  - шаги поиска (`SearchRow`) с ротацией запросов, счётчиком результатов и миниатюрами сайтов;
  - шаги открытия страниц (`OpenRow`), поиск по странице (`FindRow`), чтение ссылки (`ReadLinkRow`);
  - правая панель «Search results» (`SearchPanel`) с `SourceCard` — открывается кликом по шагу, закрывается повторным кликом.
- **Read URL** (`deepseek_read_url`) — всегда включён, отдельно от поиска. Ссылки в тексте превращаются в `[citation:N]` с hover-превью (`CitationLink` + `HoverCard`).
- **Safety check**: `{level: 'high'}` в каждом запросе; при `stop_reason: refusal` текст и thinking **отбрасываются**, показывается шаблон отказа (`describeReply`).

### 📎 Вложения
- Изображения, PDF, DOCX, XLSX, PPTX, тексты, код — белый список расширений в `services/uploadExts.ts` (~400 штук).
- Drag&drop (`useFileDrop` + `DragMask`), вставка из буфера, кнопка «скрепка».
- Максимум 50 файлов; 64 MiB для документов, 32 MiB для `user_data`; **3 параллельных загрузки** в очереди (`enqueueUpload`).
- Большие изображения автоматически ресайзятся по длинной стороне до 4096 px **перед** загрузкой (`resizeUploadImage.ts`).
- Загрузка идёт в `POST /anthropic/v1/files`, полученный `file_id` кешируется в IndexedDB; повторная отправка того же вложения не перезаливает его.
- При ошибке `invalid file_id` / `file data not found` от сервера клиент **сам** перезагружает файл и повторяет запрос (до 2 раз, с экспоненциальной задержкой).
- В превью вложений — прогресс, ошибки с причиной, кнопка «повторить» для сетевых/429/5xx.

### 🎤 Голос
- **Запись** (`services/speech/recorder.ts`): `getUserMedia` → `AudioContext` на 16 kHz → `ScriptProcessorNode` → WAV (PCM 16-bit mono). Максимум 120 с, при достижении — автостоп.
- **Распознавание**: `POST /v1/tools/asr` (`transcribe`), текст вставляется в позицию курсора.
- **Синтез**: `POST /v1/tools/tts` с `{text, voice_id, format:'pcm', filter_markdown:true}`, ответ — голый PCM 24 kHz. Плеер `readAloud.ts` создаёт `AudioBuffer`-и по мере прихода чанков и планирует их встык — звук начинается с первого кадра.
- Живой **спектр** записи (`Spectrum.tsx`) — 60 столбиков, логарифмическая раскладка 100–4000 Гц, ресемплинг через `AnalyserNode`.
- Голос выбирается в настройках: `stella` (женский) / `tide` (мужской).

### 🗂 История и хранилище
- **IndexedDB** (`services/chat/db.ts`, `idb`):
  - `sessions` — сессии целиком (`messages`, `rootMessageId`, ветки через `parentId`/`selectedChildId`);
  - `sessionSummaries` — список без тел сообщений, с индексом `fileIds`;
  - `files` — оригиналы вложений (Blob по локальному `id`);
  - `sessionsStaging`/`filesStaging` — временное хранилище для атомарного импорта.
- Кеш деталей в памяти на 5 сессий, LRU; текущая и генерирующиеся не вытесняются.
- Автосохранение — при `visibilitychange` и `pagehide`, плюс после завершения каждого стрима; несохранённое переживает перезапуск через `unsavedSessions`.
- **Экспорт/импорт ZIP** (`services/chat/history/`): формат `export_format_version: 3`, структура `manifest.json` + `chat_sessions/*.json` + `chat_session_index.json` + `chat_sessions/*_files/`. ZIP32 STORE/DEFLATE, без ZIP64/шифрования/не-ASCII имён. Импорт — через staging-таблицы: если что-то падает, старые данные не трогаются.

### 🎨 UI / темы / локализация
- Светлая / тёмная / системная темы (`useTheme` + `applyTheme`), CSS-переменные из дизайн-системы (`--dsw-*`).
- `zh-CN` / `en-US` с полным набором строк (`i18n/`), `translate()` читает текущую локаль из zustand.
- Адаптивная вёрстка: на <768 px — мобильный layout с выдвижным drawer-сайдбаром, `visualViewport` для корректной работы с экранной клавиатурой (`useMobileViewport`).
- Toast-уведомления (`Toast`), tooltips (`Tooltip`), модалки (`Modal`), кастомный `Select`, `AnchoredPosition` для всплывающих слоёв.

### ⚙️ Прочее
- Стек: React 18.3, TypeScript 7, `@rspack` (сборка + dev-server), Zustand, `idb`, `mdast`/`micromark`, `katex`, `mermaid`, `prismjs`, `fflate`.
- Без серверной части: всё хранится локально, никаких cookie, никакой телеметрии. API Key и URL лежат в `localStorage` открытым текстом (это осознанное решение для demo).
- `initChat()` при старте загружает список сессий, `ensureApiKey()` открывает настройки, если ключа ещё нет.

---

## Итого

Проект ChatDemoNodeJS — это **автономный клиент Anthropic API с упором на UX** (стриминг, ветвление, инструменты, вложения, голос) и **локальным хранением**. Благодаря настраиваемому `apiOrigin` он одинаково хорошо работает и с облачным DeepSeek, и с локальной Ollama через прокси проекта 2 — без изменения кода, только через UI.


### Возможности

- Markdown с KaTeX, Mermaid, Prism (подсветка кода, ленивая загрузка языков)
- Вложения: изображения и документы, drag&drop, вставка из буфера
- Ветвление ответов (regenerate → версии, переключение стрелками)
- Голосовой ввод (ASR) и чтение ответов (TTS PCM 24 kHz)
- Тумблеры «Глубокое мышление» и «Умный поиск»
- Импорт/экспорт истории в ZIP (`export_format_version: 3`)
- Тёмная/светлая тема, локализация `zh-CN` / `en-US`
- Всё хранится локально: IndexedDB (сессии и файлы), `localStorage` (настройки)

### Стек

React 18 · TypeScript 7 · `@rspack` · Zustand · `idb` · `mdast` + `micromark` · `katex` · `mermaid` · `prismjs` · `fflate`

### Запуск

```bash
cd chat-demo
npm install
npm run dev          # rspack dev-server
npm run build
```

Адрес API по умолчанию задаётся на этапе сборки через `__API_ORIGIN__`
(см. `rspack.config.ts`), но его можно переопределить в UI:
**Настройки → Данные → API URL**.

### Настройки приложения (`services/settings.ts`)

| Ключ                          | Назначение                          |
| ----------------------------- | ----------------------------------- |
| `chat-demo:api-key`           | API Key (в проекте 2 не проверяется)|
| `chat-demo:api-origin`        | Базовый URL API                     |
| `chat-demo:locale`            | `zh-CN` \| `en-US`                  |
| `chat-demo:theme-preference`  | `light` \| `dark` \| `system`       |
| `chat-demo:tts-voice`         | `stella` \| `tide`                  |
| `chat-demo:thinking` / `search` | тумблеры                          |

### Структура

```
src/
  services/
    api/            — HTTP-клиент Anthropic (client.ts, speech.ts, parseEvent.ts, sse.ts)
    chat/           — стор чатов: sessions, drafts, reply, attachments, backup, db
    markdown/       — KaTeX, Mermaid, Prism, парсер mdast
    speech/         — запись (WAV), чтение ответа (PCM-стрим)
    settings.ts     — persisted-настройки (zustand)
  components/       — UI (messages, chatInput, settings, search, sider)
```

---

# Проект `DeepseekToOllamaApi`

**Что это:** HTTP-прокси на Java 21, который принимает запросы в формате **Anthropic Messages API** и перекладывает их в **Ollama `/api/chat`**, а ответ Ollama (NDJSON-стрим) транслирует обратно в **SSE-формат Anthropic**. Проект 1 (`chat-demo`) думает, что разговаривает с настоящим DeepSeek/Anthropic API, но фактически его запросы уходят в локальную Ollama.

Один статический Java-файл `Main.java` + шесть вспомогательных классов. Зависимость — только `org.json`. Слушает порт **8082**, Ollama по умолчанию на `http://192.168.15.126:11434`.

---

## Что делает по шагам

### 1. Старт (`Main.main`)
1. Печатает список моделей, установленных на Ollama (`GET /api/tags`): имя, размер, семейство, параметры, квантование.
2. Выбирает модель для `/api/chat`:
   - `-Dollama.model=<name>`, если такая модель реально есть в `/api/tags`;
   - иначе `DEFAULT_MODEL = "deepseek-r1:8b"`, если есть;
   - иначе первую доступную из `/api/tags`;
   - если `/api/tags` недоступен — берёт имя как есть.
3. Поднимает `HttpServer` на порту `8082` с `CachedThreadPool` и регистрирует четыре контекста:
   - `GET /models`
   - `POST /anthropic/v1/files`
   - `DELETE /anthropic/v1/files/{id}`
   - `POST /anthropic/v1/messages`

Авторизацию не проверяет — любой `x-api-key`/`Authorization` считается валидным.

---

### 2. `GET /models` — проверка ключа
Проект 1 при сохранении API Key вызывает этот эндпоинт. Прокси возвращает JSON в формате OpenAI/Anthropic-списка моделей, где единственная модель — та, что выбрана на старте. Клиент видит «успех» и сохраняет ключ.

---

### 3. `POST /anthropic/v1/files` — загрузка файла
- Принимает `multipart/form-data` (парсит бинарно, вручную — поддерживает любые MIME).
- Поля: `purpose` (опционально, игнорируется) и `file` (обязательно).
- Размер ограничен `-Dfile.maxBytes`, по умолчанию **20 MiB**; при превышении — `413`.
- Кладёт файл в **in-memory** реестр `FileRegistry` под `file-<uuid24>`, хранит `name`, `mimeType` и `dataBase64`.
- Отвечает Anthropic-совместимым JSON:
  ```json
  {"id":"file-...","type":"file","size_bytes":12345,
   "created_at":"2026-12-04T12:00:00Z","filename":"doc.pdf","mime_type":"application/pdf"}
  ```
- При старте прокси реестр пуст, рестарт = потеря всех файлов. Проект 1 это переживает: при 400 `invalid file_id` перезальёт файл и повторит запрос.

### `DELETE /anthropic/v1/files/{id}`
Удаляет из реестра, отвечает `{"type":"file_deleted"}` или `404`.

---

### 4. `POST /anthropic/v1/messages` — основной стрим

Принимает Anthropic-запрос:
```json
{
  "model":  "...",           // игнорируется
  "system": "...",           // → system-сообщение Ollama
  "messages": [
    {"role":"user",      "content":"..." | [блоки]},
    {"role":"assistant", "content":"..." | [блоки]},
    {"role":"latest_reminder", "content":"..."}   // вынимается отдельно
  ],
  "stream": true
}
```

**Разбор (`parseInput`):**
1. Вынимает `system` и `latest_reminder` (последнее значение перекрывает).
2. Отбрасывает всё, кроме `user`/`assistant`, и находит **последнее user-сообщение** (в него попадут картинки).
3. **Скользящее окно** (`computeWindowStart`): идёт с конца истории, копит «стоимость» сообщений в символах. Бюджет — `MAX_PROMPT_CHARS = 6000`, всегда оставляет минимум `MIN_KEEP_MESSAGES = 4` последних. Отрезанное заменяется в system строкой `[earlier history omitted, N messages]`.
4. Собирает system-сообщение для Ollama: `system` + маркер обрезки + `[context: <latest_reminder>]`.
5. Преобразует каждое сообщение:
   - **user**: только текстовые блоки (`extractUserText`); если есть `image`/`document`-блоки с `file_id` — для исторических упоминает их как `[attached file: name]`, а для **последнего** user'а дополнительно вытаскивает `images[]` (base64) — только `image`-блоки.
   - **assistant**: только текстовые блоки. Обрезка: user до `MAX_USER_CHARS = 8000`, assistant до `MAX_ASSISTANT_CHARS = 4000`.
   - Блоки `thinking`, `server_tool_use`, `web_search_tool_result` и т.п. просто игнорируются.

**Отправка в Ollama (`OllamaClient.chatStream`):**
- `POST {OLLAMA_BASE_URL}/api/chat` с `{model, messages, stream:true}`, заголовок `Accept: application/x-ndjson`.
- Читает ответ построчно; каждая непустая NDJSON-строка уходит в колбэк `onLine`.

**Обратная трансляция в SSE Anthropic:**
1. `message_start` с `id=msg-<uuid>`, `model=<выбранная>`, `usage=0`.
2. `content_block_start` (index=0, type=`text`, пустой текст).
3. На каждую строку Ollama:
   - если `error` в чанке — SSE-фрейм `{"error":{"message":...}}` и закрытие;
   - если есть `message.content` — `content_block_delta` с `text_delta`;
   - если `done:true` — `finish()`: `content_block_stop` → `message_delta` (`stop_reason = "max_tokens"`, если Ollama вернул `done_reason:"length"`, иначе `"end_turn"`) → `message_stop` и закрытие потока.
4. `onEnd` (страховка, если Ollama закрылась без `done:true`) идемпотентно вызывает тот же `finish`.

Все ошибки (сеть, HTTP 4xx/5xx от Ollama, парсинг) превращаются в SSE-фрейм `{"error":{"message":"..."}}` — проект 1 через `isErrorBody` распознаёт его как `ApiError('stream', ...)`.

---

## Что прокси **не** умеет

- **Thinking / tool_use**: `server_tool_use`, `web_search_tool_result`, `thinking`-блоки запроса отбрасываются, в ответе их никогда нет.
- **Множественные блоки в ответе**: SSE всегда содержит ровно один `content_block` (type=`text`).
- **Документы (PDF, DOCX, XLSX, PPTX)** в Ollama: загружаются, хранятся в реестре, упоминаются в тексте как `[attached file: name]`, но **содержимое не передаётся** — ограничение Ollama (принимает только изображения через `images[]`).
- **Персистентность**: файлы и выбранная модель живут только в памяти процесса. Рестарт = пустой реестр.
- **Аутентификация**: `x-api-key` / `Authorization` игнорируются, CORS открыт (`Access-Control-Allow-Origin: *`).
- **Usage / токены**: в SSE всегда нули, реальные счётчики Ollama не транслируются.
- **Несколько параллельных сообщений в одном запросе** — не поддерживается, обрабатывается только последнее user-сообщение.

---

## Зачем это нужно

Проект 1 рассчитан на облачный DeepSeek. Прокси позволяет запустить тот же UI **полностью офлайн**, без API-ключа и без интернета:

- в настройках клиента меняется только **API URL** (`Настройки → Данные → API URL` → `http://127.0.0.1:8082`);
- вся логика UI (ветвление, вложения, экспорт/импорт, TTS/ASR, поиск по markdown) продолжает работать;
- ответы генерирует локальная модель через Ollama, а файлы-картинки реально уходят в модель как `images[]`.

По сути это **шифр-переходник между двумя несовместимыми API**: Anthropic Messages (SSE, блоки, `file_id`) ↔ Ollama Chat (NDJSON, `images[]`, плоский текст).


### Требования

- JDK 21
- Ollama на `http://192.168.15.126:11434` (можно поменять в `Main.OLLAMA_BASE_URL`)
- Минимум одна установленная модель (`ollama pull <name>`)

### Запуск

```bash
cd DeepseekToOllamaApi
mvn package                    # или javac по classpath с org.json-*.jar
java -jar target/DeepseekToOllamaApi-1.0-SNAPSHOT.jar
```

Прокси слушает **`http://127.0.0.1:8082`**. При старте печатает список моделей
Ollama и выбранную модель.

### JVM-параметры

| Параметр                 | По умолчанию           | Смысл                                 |
| ------------------------ | ---------------------- | ------------------------------------- |
| `-Dollama.model=`        | `deepseek-r1:8b`       | Желаемая модель (если её нет — первая доступная) |
| `-Dollama.readTimeoutSec=`| 600                   | Таймаут чтения ответа Ollama          |
| `-Dfile.maxBytes=`       | 20971520 (20 MiB)      | Лимит размера загружаемого файла      |

### Эндпоинты

| Метод  | Путь                          | Назначение                          |
| ------ | ----------------------------- | ----------------------------------- |
| `GET`  | `/models`                     | `verifyApiKey` из проекта 1         |
| `POST` | `/anthropic/v1/files`         | multipart-загрузка, ответ `{id,...}`|
| `DELETE`| `/anthropic/v1/files/{id}`   | удаление из in-memory реестра       |
| `POST` | `/anthropic/v1/messages`      | SSE-стрим Anthropic                 |

CORS открыт (`Access-Control-Allow-Origin: *`), авторизация не проверяется.

### Ограничения

- **Файлы живут в памяти**: рестарт прокси = все `file_id` невалидны.
  Клиент это переживает — проект 1 при 400 `invalid file_id` перезаливает
  файл и повторяет запрос (см. `services/chat/store.ts → prepareFiles`).
- **Только изображения** уходят в Ollama. PDF/DOCX загружаются и
  упоминаются как `[attached file: name]`, но содержимое не передаётся.
- **Скользящее окно**: история обрезается до ~6000 символов, минимум
  4 последних сообщения сохраняются. Отрезанное заменяется строкой
  `[earlier history omitted, N messages]` в system prompt.
- **Один текстовый блок**: SSE-ответ всегда содержит ровно один
  `content_block` (type=`text`), даже если Ollama вернула бы несколько.
- **Нет thinking / tool_use**: `server_tool_use` и `thinking` блоки
  запроса от проекта 1 прокси игнорирует.
- `latest_reminder` из проекта 1 подставляется в system prompt как
  `[context: ...]`.

### Пример ручной проверки

```bash
curl -s http://127.0.0.1:8082/models
# {"object":"list","data":[{"id":"deepseek-r1:8b",...}]}

curl -N -X POST http://127.0.0.1:8082/anthropic/v1/messages \
  -H 'Content-Type: application/json' \
  -d '{"model":"ignored","system":"You are helpful.",
       "messages":[{"role":"user","content":"Hello"}],"stream":true}'
# data: {"type":"message_start",...}
# data: {"type":"content_block_start",...}
# ...
```
## Конфигурация (`config.json`)

Если `config.json` не найден ни по `-Dconfig=`, ни в аргументе, ни рядом
с JAR, ни в рабочем каталоге — он **создаётся автоматически** со значениями
по умолчанию и сразу применяется. При первом запуске в логе будет:

    [Config] создан файл по умолчанию: /opt/proxy/config.json
    [Config] loaded: /opt/proxy/config.json

### Комментарии в файле

Поддерживаются однострочные `//` и многострочные `/* … */` — они
вырезаются перед парсингом JSON, поэтому файл остаётся читаемым:

    {
      // Порт прослушивания
      "port": 8082,

      /* Базовый URL Ollama. Без завершающего слэша. */
      "ollama_url": "http://192.168.15.126:11434",

      "model": "deepseek-r1:8b",
      "api_keys": []
    }

Символы `//` и `/* */` **внутри строковых значений** не считаются
комментариями: `"http://example.com"` распарсится правильно.

---

## Совместный запуск

1. Поднять Ollama на `192.168.15.126:11434` (или поменять `OLLAMA_BASE_URL`).
2. `java -jar DeepseekToOllamaApi-1.0-SNAPSHOT.jar` — прокси на `:8082`.
3. `cd chat-demo && npm run dev` — UI на `http://localhost:8080`.
4. В UI: **Настройки → Данные**:
   - API URL: `http://127.0.0.1:8082`
   - API Key: любой непустой (например `local-dev`, уже стоит по умолчанию).
5. Начать чат. Для локальной сети (с телефона) замените `127.0.0.1`
   на IP компьютера — прокси слушает все интерфейсы.

---

## Лицензия

MIT (см. `chat-demo/package.json`).
```