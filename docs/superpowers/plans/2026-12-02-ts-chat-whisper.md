# Веб-чат на TypeScript + голосовой ввод через Whisper — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Заменить дефолтный шаблон Vite в `tsService/tsService` на рабочий чат с ИИ-ассистентом (дизайн 1:1 по макету `tsService/Чат-html/Main.dc.html`): сообщения и инлайн-клавиатуры через существующий API `bankService`, голосовой ввод через новый локальный Python-сервис `whisper-service`.

**Architecture:** Фронтенд сам пишет аудио (`MediaRecorder`) и шлёт его напрямую в `whisper-service` (FastAPI + faster-whisper), получает текст и отправляет его в чат как обычное сообщение. Java-код (`bankService`) **не меняется вообще** — фронтенд потребляет уже работающие эндпоинты `ChatController` / `ConversationController`. Аудио и транскрипция не покидают docker-сеть (инвариант «данные не выходят из периметра»).

**Tech Stack:** React 19 + TypeScript + Vite 8 (существующий `tsService/tsService`), Vitest, FastAPI + `faster-whisper` (модель `small`, compute_type `int8`), docker-compose.

**Spec:** Утверждено пользователем в диалоге 2026-12-02 (краткий дизайн: клиент SSE + callback-кнопки, голос напрямую фронт → whisper, файл тестовых вводов, полная проверка). Этот файл самодостаточен: точные контракты бэкенда приведены ниже.

---

## Global Constraints (для всех задач)

1. **`bankService` (Java) не изменяется.** Ни один таск не трогает файлы в `bankService/src`.
2. Данные не покидают контур: whisper-модель локальная, никаких внешних API. Frontend ↔ whisper ходит через прокси nginx (`/api/whisper/...`).
3. Все запросы к `/api/**` идут с заголовком `X-User-Id: demo-user` (константа `USER_ID = 'demo-user'` в `src/api/chat.ts`).
4. UI-тексты — на русском. Дизайн-токены из макета, копировать дословно:
   - фон кадра `#0E1621`, текст `#E9F1F7`, шрифт `Inter` (400/500/600/700);
   - шапка: `linear-gradient(135deg,#0A3560 0%,#0B4B5C 55%,#0E5A3A 100%)`, белый круг 44px с логотипом-галочкой (SVG из макета), «Ассистент банка» / «ИИ · отвечает сразу», под шапкой полоска 4px `linear-gradient(90deg,#F2E83A 0%,#3FB37F 50%,#1590E6 100%)`;
   - пузырь ассистента: `#17212B`, border `1px #2B3B4B`, radius `4px 18px 18px 18px`, padding `12px 16px`, 15px/1.45;
   - пузырь пользователя: `#0B6FBF`, radius `18px 18px 4px 18px`, max-width `260px`;
   - инфокарта: пузырь ассистента с полоской-градиентом 4px сверху, подпись 13px `#9FB3C4`, значение 28px weight 700;
   - клавиатура: grid, gap 4px, кнопки height 44px, radius 10px, bg `#243447`, 14px/600, белый;
   - композер: подложка `#131C27`, border-top `#2B3B4B`; пилюля ввода `#17212B`, border `1.5px #4A6075`, radius 24px, height 48px, placeholder «Напишите сообщение…»; кнопка отправки — круг 38px `#0B6FBF` (SVG-стрелка вверх из макета); кнопка микрофона — круг 48px `#17803F` (SVG-микрофон из макета);
   - кадр 390px шириной, центрируется на десктопе, на мобильных — 100%.
5. tsconfig строгий: `verbatimModuleSyntax`, `noUnusedLocals`, `erasableSyntaxOnly` — типы импортировать только через `import type`, не оставлять неиспользуемых сущностей.
6. Порты: фронт `90` (nginx), bankservice `8090`, whisper внутри сети `8000`, наружу только `127.0.0.1:8101` (для отладки и vite dev proxy).

## Точный контракт бэкенда (не выдумывать!)

**`POST /api/chat/conversations`** — body: `{ "title": "..." }` (опционально) → `201 ConversationDto { id: UUID, title: string|null, createdAt, updatedAt }`.

**`GET /api/chat/conversations?limit=20`** → `ConversationDto[]`.

**`GET /api/chat/conversations/{id}/messages?limit=50&before=<ISO>`** → `MessageDto[]`.

**`POST /api/chat/messages`** — body `{ conversationId: UUID, text: string(1..2000) }`, `Accept: text/event-stream`. Ответ — SSE-поток с именованными событиями (формат: `event:<имя>\ndata:<JSON>\n\n`):
- `start` → `{"conversationId":"...","assistantMessageId":"...","userMessage":MessageDto}`
- `delta` → `{"messageId":"...","text":"слово "}` — текст наращивается по словам
- `card` → `{"messageId":"...","card":{"title":"...","value":"...","caption":"...|null"}}`
- `keyboard` → `{"messageId":"...","keyboard":[[KeyboardButton,...],...]}` (ряды кнопок)
- `done` → `{"messageId":"...","status":"done","createdAt":"..."}`
- `error` → `{"code":"...","message":"...","retryable":true|false}`

**`POST /api/chat/messages/callback`** — body `{ conversationId, callback: string, messageId?: UUID, buttonId?: string }`, тот же SSE-формат. Ошибки: `409` `ButtonAlreadyPressedException` (повторное нажатие), `404` `ButtonNotFoundException`.

```ts
// MessageDto (массивы клавиатуры — ряды)
interface MessageDto {
  id: string; conversationId: string;
  role: 'USER' | 'ASSISTANT';
  text: string | null;
  card: { title: string; value: string; caption?: string } | null;
  keyboard: KeyboardButton[][] | null;
  keyboardDisabled: boolean | null;
  selectedButtonId: string | null;   // id уже нажатой callback-кнопки
  status: string;                    // STREAMING | DONE | ERROR
  createdAt: string;                 // ISO instant
}
interface KeyboardButton {
  id?: string;                       // обязателен у callback
  label?: string;                    // обязателен у reply
  kind: 'reply' | 'callback' | 'link';
  payload?: string;                  // у callback
  href?: string;                     // у link
}
```

**Правила кнопок:** `reply` → нажатие отправляет `label` как обычный текст в `POST /api/chat/messages`; `callback` → `POST /api/chat/messages/callback` с `callback = payload`, `messageId` и `buttonId` = id кнопки; `link` → обычная `<a href target=_blank>`. `keyboardDisabled === true` или кнопка уже нажата (id === `selectedButtonId`) → disabled.

## Review Focus

Входы/отказы, которые не покрыты тестами отдельных тасков напрямую — проверяются тестами, перечисленными в скобках:

1. **SSE-событие пришло с задержкой/разбито на несколько чанков сети** (JSON «допиливается» частями) — парсер буферизует до пустой строки, ничего не теряется и не дублируется (тест в Задаче 1).
2. **Whisper вернул пустую транскрипцию (тишина/шум)** — текст не отправляется в чат, пользователь видит подсказку «Не расслышал…» (тест в Задаче 3 + чеклист Задачи 8).
3. **Нет доступа к микрофону / MediaRecorder недоступен (не https и не localhost)** — кнопка микрофона скрыта, чат работает текстом (тест в Задаче 3).
4. **Повторное нажатие callback-кнопки → 409 ButtonAlreadyPressed** — кнопка блокируется после первого нажатия, ошибка показывается как сообщение в чате, чат не ломается (тест в Задаче 2 + чеклист Задачи 8).
5. **Пустой текст или > 2000 символов** — клиент валидирует локально, запрос не отправляется, inline-ошибка (тест в Задаче 2).
6. **SSE-событие `error` или обрыв сети** — в чате появляется сообщение об ошибке, стрим корректно завершается, можно продолжать диалог (тест в Задаче 1/2 + чеклист Задачи 8).

---

### Task 1: Типы + SSE-парсер (с Vitest)

**Files:**
- Create: `tsService/tsService/src/api/types.ts`
- Create: `tsService/tsService/src/api/sse.ts`
- Test: `tsService/tsService/src/api/sse.test.ts`
- Modify: `tsService/tsService/package.json` (devDep `vitest`, script `"test": "vitest run"`)

**Interfaces (Produces):**
- `types.ts`: `Role`, `InfoCard`, `KeyboardButton`, `ChatMessage` (= MessageDto из контракта, но `id/conversationId: string`), `Conversation`, `SseEvent` — дискриминированное объединение `StartEvent | DeltaEvent | CardEvent | KeyboardEvent | DoneEvent | ErrorEvent` с полями ровно как в контракте.
- `sse.ts`: `interface SseMessage { event: string; data: string }` и `async function* parseSseStream(body: ReadableStream<Uint8Array>): AsyncGenerator<SseMessage>` — буферизует байты (TextDecoder), сплит по `\n\n` (терпит `\r\n`), поля `event:` и `data:`; несколько строк `data:` в одном событии склеиваются через `\n`; события без имени получают `event: 'message'`.

- [ ] **Step 1: Установить vitest** — `cd tsService/tsService && npm i -D vitest`, в package.json script `"test": "vitest run"`.
- [ ] **Step 2: Написать падающий тест** `sse.test.ts`: (a) подаёт конкатенацию `new TextEncoder().encode(...)` двух чанков, разрезающих JSON посередине — генератор выдаёт ровно одно событие `delta` с полным JSON; (b) два события подряд — два результата в правильном порядке; (c) `\r\n`-окончания; (d) событие без имени → `'message'`; (e) несколько `data:` строк → склеены `\n`.
- [ ] **Step 3: Запустить** `npm test` — ожидается FAIL (`Cannot find module .../sse`).
- [ ] **Step 4: Реализовать** `types.ts` и `parseSseStream` (минимально для тестов).
- [ ] **Step 5: Запустить** `npm test` — PASS. Затем `npx tsc -b` — без ошибок.
- [ ] **Step 6: Commit** `git add ... && git commit -m "feat(tsService): SSE parser + chat API types"`

### Task 2: API-клиент чата

**Files:**
- Create: `tsService/tsService/src/api/chat.ts`
- Test: `tsService/tsService/src/api/chat.test.ts`

**Interfaces:**
- Consumes: `parseSseStream` (Task 1), типы из `types.ts`.
- Produces:
```ts
const USER_ID = 'demo-user'
class ApiError extends Error { status: number; code?: string }
async function createConversation(title?: string): Promise<Conversation>            // POST /api/chat/conversations
async function listConversations(limit?: number): Promise<Conversation[]>           // GET /api/chat/conversations
async function getMessages(conversationId: string, limit?: number): Promise<ChatMessage[]>
interface StreamHandlers { onStart?, onDelta?, onCard?, onKeyboard?, onDone?, onError? } // сигнатуры: onStart(StartEvent), onDelta(messageId: string, text: string), onCard(messageId, card: InfoCard), onKeyboard(messageId, keyboard: KeyboardButton[][]), onDone(messageId), onError(e: ErrorEvent)
async function sendMessage(conversationId: string, text: string, handlers: StreamHandlers, signal?: AbortSignal): Promise<void>
async function sendCallback(conversationId: string, callback: string, messageId?: string, buttonId?: string, handlers?: StreamHandlers): Promise<void>
```
- `sendMessage` валидирует текст ДО fetch: пустой/бельсячий или длиннее 2000 → бросок `ApiError` со `status: 400` без сети; делает `fetch('/api/chat/messages', { method:'POST', headers:{...,'Accept':'text/event-stream'}, body: JSON, signal })`, при не-200 бросает `ApiError(status)`, иначе читает `res.body` через `parseSseStream`, парсит `JSON.parse(data)` в `SseEvent` и dispatch по имени; неизвестные имена молча пропускаются; после `done`/`error` функция завершается.
- `sendCallback` при 409 бросает `ApiError(409, 'BUTTON_ALREADY_PRESSED')`.

- [ ] **Step 1: Падающие тесты** `chat.test.ts` (глобальный `fetch` замокать через `vi.stubGlobal`): (a) валидация пустого/длинного текста бросает 400 без вызова fetch; (b) sendMessage с потоковым ответом из чанков вызывает `onStart`, `onDelta`×N, `onCard`, `onKeyboard`, `onDone` в порядке событий; (c) SSE-событие `error` → `onError` вызван, промис завершается нормально; (d) 409-ответ sendCallback → `ApiError` со status 409; (e) заголовок `X-User-Id: demo-user` присутствует в fetch-запросе.
- [ ] **Step 2: Запустить** `npm test` — FAIL.
- [ ] **Step 3: Реализовать** `chat.ts`.
- [ ] **Step 4: `npm test` и `npx tsc -b`** — PASS, без ошибок типов.
- [ ] **Step 5: Commit** `git commit -m "feat(tsService): typed chat API client (SSE + callback buttons)"`

### Task 3: Голосовой модуль (MediaRecorder → whisper)

**Files:**
- Create: `tsService/tsService/src/api/voice.ts`
- Test: `tsService/tsService/src/api/voice.test.ts`

**Interfaces:**
```ts
interface TranscribeResult { text: string; language: string }
async function transcribe(blob: Blob): Promise<TranscribeResult>
// POST /api/whisper/transcribe, multipart, поле файла "file" (имя voice.webm),
// ответ 200 {"text": string, "language": string}; не-2xx → ApiError.
function isVoiceSupported(): boolean
// true только если typeof MediaRecorder !== 'undefined' И navigator.mediaDevices?.getUserMedia существует
class VoiceRecorder {
  start(): Promise<void>   // getUserMedia({audio:true}) + new MediaRecorder(stream, {mimeType: 'audio/webm;codecs=opus' если поддерживается, иначе 'audio/mp4'})
  stop(): Promise<Blob>    // резолвится blob'ом записи, треки стрима останавливаются
}
```

- [ ] **Step 1: Падающие тесты** (fetch мокается; MediaRecorder в тестах не используется — тестируется только клиент и guard): (a) `transcribe` отправляет multipart с полем `file` и возвращает `{text,language}` из JSON; (b) 500-ответ → `ApiError(500)`; (c) `isVoiceSupported()` при отсутствии `navigator.mediaDevices` → `false`.
- [ ] **Step 2: `npm test`** — FAIL.
- [ ] **Step 3: Реализовать** `voice.ts`.
- [ ] **Step 4: `npm test` + `npx tsc -b`** — PASS.
- [ ] **Step 5: Commit** `git commit -m "feat(tsService): voice recorder client for whisper service"`

### Task 4: UI чата по макету

**Files:**
- Modify: `tsService/tsService/src/App.tsx` (заменить шаблон целиком)
- Create: `tsService/tsService/src/components/Header.tsx` — шапка + градиентная полоска (SVG-логотип и текст из макета).
- Create: `tsService/tsService/src/components/MessageList.tsx` — пузыри USER/ASSISTANT, инфокарта (полоска-градиент + caption/value), инлайн-клавиатура (grid, `reply`/`callback`/`link` по правилам из контракта; disabled если `keyboardDisabled` или `selectedButtonId === btn.id`; callback-кнопки disable после клика локально).
- Create: `tsService/tsService/src/components/Composer.tsx` — пилюля ввода + кнопка отправки + зелёный микрофон; состояние записи: пульсация кнопки (CSS animation) и счётчик секунд.
- Modify: `tsService/tsService/src/App.css` / `src/index.css` — токены из Global Constraints п.4; классы `.chat-frame`, `.chat-header`, `.msg-user`, `.msg-assistant`, `.msg-card`, `.kb`, `.kb-btn`, `.composer`, `.mic-btn` и т.п.
- Modify: `tsService/tsService/index.html` — подключить шрифт Inter (Google Fonts, как в макете), `<html lang="ru">`, title «Чат с ИИ-ассистентом».

**Interfaces:**
- Consumes: `chat.ts` (`createConversation`, `listConversations`, `getMessages`, `sendMessage`, `sendCallback`, `ApiError`), `voice.ts` (`VoiceRecorder`, `transcribe`, `isVoiceSupported`), типы `types.ts`.

**Поведение (зафиксировано):**
- Монтирование: `listConversations(1)` → если есть, берём последнюю и `getMessages(id, 50)`; иначе `createConversation()` и стартовое сообщение не рисуем (первым ответит бэкенд).
- Отправка: пользовательский пузырь рисуется сразу (optimistic, временный id), ассистентский появляется после `start`, текст наращивается по `delta`, `card`/`keyboard` прикрепляются к нему, `done` финализирует. Локальная валидация текста (пустой/>2000) показывает inline-ошибку под пилюлей.
- Кнопки: `reply` → `sendMessage(label)`; `callback` → `sendCallback(payload, messageId, buttonId)`; `link` → `<a href target="_blank" rel="noreferrer">`. `ApiError 409` → показать сообщение об ошибке в чате, чат продолжает работать.
- Голос: кнопка скрыта, если `!isVoiceSupported()`; клик → `start()`, повторный клик → `stop()` → `transcribe(blob)` → **текст кладётся в поле ввода (НЕ отправляется автоматически)** — пользователь проверяет и жмёт «отправить». Пустой `text` из транскрипции → placeholder-подсказка «Не расслышал…» вместо вставки (Review Focus п.2). Ошибка транскрипции → inline-ошибка.
- Скролл: автоскролл вниз при новых дельтах, если пользователь у нижнего края.

- [ ] **Step 1: Реализовать** компоненты и стили (тест — сборка, см. Step 2; E2E-чек — Задача 8).
- [ ] **Step 2: Проверить** `npm run build` (tsc + vite) — без ошибок; `npm run lint` (oxlint) — без ошибок; `npm test` — прежние PASS.
- [ ] **Step 3: Commit** `git commit -m "feat(tsService): chat UI per mockup (SSE streaming, keyboards, voice input)"`

### Task 5: Файл тестовых вводов + раннер

**Files:**
- Create: `tsService/tsService/src/dev/demoInputs.ts` — единственный источник фраз для UI и скрипта.
- Create: `tsService/tsService/scripts/send-demo-inputs.mts` — раннер.
- Modify: `tsService/tsService/package.json` — devDep `tsx`, script `"demo:inputs": "tsx scripts/send-demo-inputs.mts"`.

**Interfaces:**
```ts
// demoInputs.ts
export interface DemoInput { id: string; text: string; note: string }
export const demoInputs: DemoInput[]
```
Обязательный состав фраз (из README «Что показать жюри», порядок важен — подтверждения последовательны):
1. `transactions-july` «покажи транзакции за июль по аренде» — поиск;
2. `spend-november` «Сколько я потратил в ноябре?» — инфокарта;
3. `draft-payment` «заплати 193000003 1200 рублей за поставку» — драфт + клавиатура подтверждения;
4. `confirm-yes` «да» — исполняет драфт из п.3;
5. `forecast` «спрогнозируй денежный поток»;
6. `explain` «почему ты так решил?»;
7. `nonsense` «абракадабра 123» — честный «не понял»;
8. `too-long` строка 2500 символов («а».repeat(2500)) — локальная валидация 400;
9. `help` «помоги» — стартовое меню/клавиатура.

Раннер (`send-demo-inputs.mts`): `BASE_URL = process.env.BASE_URL ?? 'http://localhost:90'`, `USER_ID = 'demo-user'`; создаёт диалог `POST /api/chat/conversations`, затем для каждого ввода печатает `ВВОД [id]: <text>`, шлёт `POST /api/chat/messages`, собирает SSE до `done`/`error`, печатает `ОТВЕТ: <полный текст>` + строку кнопок `[reply] label | [callback] payload` + `[card] title: value`; HTTP-ошибку печатает как `ОШИБКА <status> <body>` и продолжает; в конце `process.exitCode = 0`.

- [ ] **Step 1: Написать** `demoInputs.ts` и раннер.
- [ ] **Step 2: Проверить сборку:** `npx tsc -b` и `npm test` — PASS (`demoInputs.ts` входит в tsconfig `src`, типы должны сходиться).
- [ ] **Step 3: Commit** `git commit -m "feat(tsService): demo inputs fixture + API runner script"`

### Task 6: Python whisper-сервис

**Files:**
- Create: `whisper-service/main.py`
- Create: `whisper-service/requirements.txt` — `fastapi`, `uvicorn[standard]`, `python-multipart`, `faster-whisper`
- Create: `whisper-service/test_service.py`
- Create: `whisper-service/Dockerfile`

**Interfaces:**
- `GET /health` → `{"status":"ok","model":<WHISPER_MODEL>}` (без загрузки модели).
- `POST /transcribe` — multipart `file`; 400 если файл пустой; 415 если content_type не начинается с `audio/` и не `application/octet-stream`; иначе текст из аудио → `{"text": str, "language": str}`.
- Модель: ленивый синглтон `get_model() -> WhisperModel`; env `WHISPER_MODEL` (default `small`), `WHISPER_COMPUTE_TYPE` (default `int8`); язык: авто-детект (не фиксировать `ru`), но возвращать определённый.
- Реализация транскрипции: `segments, info = model.transcribe(audio_path)`; текст = конкатенация `segment.text`. Декодер у faster-whisper (PyAV) понимает webm/opus и wav — конвертация не нужна.

- [ ] **Step 1: Падающие тесты** `test_service.py` (FastAPI `TestClient`, `monkeypatch.setattr("main.get_model", ...)` — модель не грузится): (a) `/health` → 200 и `status=="ok"`; (b) `/transcribe` с фейковым wav-файлом и замоканной моделью, возвращающей один сегмент «привет» и язык `ru` → 200 `{"text":"привет","language":"ru"}`; (c) content_type `text/plain` → 415; (d) пустой файл → 400.
- [ ] **Step 2: Запустить:** `cd whisper-service && python3 -m venv .venv && source .venv/bin/activate && pip install -q fastapi uvicorn[standard] python-multipart pytest httpx && python -m pytest -q` — сначала FAIL (файла main.py нет), после Step 3 PASS. **faster-whisper сюда не ставить** (тяжёлый; нужен только в docker-образе и живой проверке) — `main.py` импортирует `faster_whisper` лениво внутри `get_model()`.
- [ ] **Step 3: Реализовать** `main.py` (uvicorn `main:app`, host 0.0.0.0, port 8000) и повторить тесты — PASS.
- [ ] **Step 4: Dockerfile:** база `python:3.11-slim`, `apt-get install -y ffmpeg` (нужен декодеру), `pip install -r requirements.txt`, `EXPOSE 8000`, `CMD ["uvicorn","main:app","--host","0.0.0.0","--port","8000"]`.
- [ ] **Step 5: Commit** `git commit -m "feat(whisper): local speech-to-text service (FastAPI + faster-whisper)"`

### Task 7: Инфраструктура (compose + nginx + vite proxy)

**Files:**
- Modify: `docker-compose.yml` — сервис `whisper` после `mock-bank`:
```yaml
  whisper:
    build: ./whisper-service
    restart: unless-stopped
    environment:
      WHISPER_MODEL: ${WHISPER_MODEL:-small}
      WHISPER_COMPUTE_TYPE: ${WHISPER_COMPUTE_TYPE:-int8}
    ports:
      - "127.0.0.1:8101:8000"   # наружу только localhost: vite dev proxy и curl-отладка
    networks: [backend]
```
и в `frontend.depends_on` добавить `whisper` (nginx резолвит имя при старте).
- Modify: `tsService/tsService/nginx.conf` — **до** `location /api/` (nginx выбирает самый длинный префикс, но порядок в файле читаемее):
```nginx
    location /api/whisper/ {
        proxy_pass http://whisper:8000/;
        proxy_set_header Host $host;
        client_max_body_size 25m;
        proxy_read_timeout 120s;
    }
```
- Modify: `tsService/tsService/vite.config.ts` — `server.proxy`: ключ `'/api/whisper'` **объявить раньше** `'/api'` (мэтчится по порядку):
```ts
server: { proxy: {
  '/api/whisper': { target: 'http://localhost:8101', changeOrigin: true, rewrite: (p) => p.replace(/^\/api\/whisper/, '') },
  '/api': { target: 'http://localhost:8090', changeOrigin: true },
} }
```

- [ ] **Step 1: Внести** три правки.
- [ ] **Step 2: Проверить:** `docker compose config -q` — валиден; `npm run build` — PASS.
- [ ] **Step 3: Commit** `git commit -m "feat(infra): whisper service in compose + nginx/vite proxy"`

### Task 8: Полная проверка работы и качества

Ничего нового не пишется — только проверка. Порядок обязателен.

- [ ] **Step 1: Регресс бэкенда:** `cd bankService && ./gradlew test` — все тесты зелёные (эталон README: 70 тестов, 1 скип).
- [ ] **Step 2: Качество фронта:** `cd tsService/tsService && npm run test && npm run lint && npm run build` — всё PASS/без ошибок.
- [ ] **Step 3: Тесты whisper:** `cd whisper-service && source .venv/bin/activate && python -m pytest -q` — PASS.
- [ ] **Step 4: Поднять стек:** из корня `SPRING_PROFILES_ACTIVE=demo ./scripts/demo.sh up && ./scripts/demo.sh warm`; дождаться `./scripts/demo.sh status` (bankservice, mock-bank, frontend, whisper — healthy/started).
- [ ] **Step 5: Smoke API:** `curl -s http://localhost:8101/health`; `curl -s -X POST http://localhost:90/api/chat/conversations -H 'X-User-Id: demo-user' -H 'Content-Type: application/json' -d '{}'` → 201 с `id`.
- [ ] **Step 6: Тестовые вводы через раннер:** `cd tsService/tsService && npm run demo:inputs` — 9 вводов из `demoInputs.ts`, каждый с осмысленным ответом; зафиксировать вывод, особое внимание: карта расходов (событие `card`), клавиатура подтверждения (событие `keyboard`), «да» исполняет платёж, 2500 символов → локальная ошибка 400.
- [ ] **Step 7: Голос по-настоящему:** сгенерировать аудио с речью и проверить сквозной путь — `say -v Milena -o /tmp/test-voice.aiff "Переведи тысячу рублей Ивану" && ffmpeg -y -i /tmp/test-voice.aiff /tmp/test-voice.wav && curl -s -F "file=@/tmp/test-voice.wav" http://localhost:8101/transcribe` → JSON с распознанным текстом (файл `/tmp/test-voice.wav` удалить после).
- [ ] **Step 8: Браузерный чеклист** (`http://localhost:90`, DevTools):
  - дизайн совпадает с макетом (шапка-градиент, пузыри, клавиатура, композер с микрофоном);
  - текст → стриминг по словам, карта и кнопки рендерятся;
  - нажатие reply-кнопки отправляет её label; callback-кнопка блокируется после нажатия (409 не валит чат);
  - без микрофона/запрета доступа кнопка скрыта или ошибка inline, чат жив;
  - запись голоса → текст появляется в поле ввода (не отправляется сам), пустая транскрипция → «Не расслышал…»;
  - обрыв сети (DevTools offline на 3 сек) → сообщение об ошибке, после возврата сети диалог продолжается.
- [ ] **Step 9: Итог:** при всех зелёных шагах — commit остальных файлов, если остались незакоммиченные, и короткий отчёт (что проверено, выводы раннера, результат whisper).

## Критерии готовности (Definition of Done)

1. `gradlew test`, `vitest`, `oxlint`, `tsc -b`, `pytest` — зелёные.
2. `npm run demo:inputs` против живого стека даёт осмысленные ответы на все 9 вводов.
3. `curl /transcribe` с реальным wav возвращает текст; в браузере голос дойдёт до поля ввода.
4. Java-код не изменён (`git diff bankService` пуст).
