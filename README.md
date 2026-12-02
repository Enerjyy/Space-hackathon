# Банковский AI-агент для ИП (мок-API банка)

Детерминированный агент-симуляция для предпринимателя: поиск транзакций, подготовка
платежа с **явным подтверждением**, прогноз денежного потока, объяснение решений
(«почему ты так решил?»). Реального API банка нет — весь слой данных эмулируется
моком; при появлении реального API меняется только адаптер.

Полный контекст задачи, ADR и инварианты — в [`docs/TASK_MAP.md`](docs/TASK_MAP.md).
План кэширования NLU — в [`docs/CACHE_PLAN.md`](docs/CACHE_PLAN.md).
Пошаговый демо-сценарий — в [`docs/DEMO.md`](docs/DEMO.md).

## Стек

- **bankService** — Spring Boot (Java 21, Gradle Kotlin DSL, multi-module), оркестратор агента,
  HTTP-клиент мок-банка, трейс, Telegram/веб-каналы.
- **mockBank** — отдельный HTTP-сервис мок-банка (Spring Boot, порт `8100`, БД `mockbank`),
  REST по контрактам, персистентное состояние, режимы сбоев + latency (ADR-3).
- **PostgreSQL 16** — порт `5442` (docker-compose), две БД: `bankdb` и `mockbank`, схема через Flyway.
- **Ollama** — локальная модель `qwen2.5:7b-instruct` (ADR-1/ADR-10), порт `11434`
  наружу **не публикуется** (только внутренняя сеть compose).
- **tsService** — React/Vite фронтенд (порт `90`).

## Быстрый старт

```bash
# 1. Поднять стек (mock-профиль по умолчанию; demo — TTL молчания 60 c)
SPRING_PROFILES_ACTIVE=demo ./scripts/demo.sh up

# 2. Скачать и прогреть модель Ollama (первый запрос в демо будет быстрым)
./scripts/demo.sh warm

# 3. Задать токен Telegram-бота (если ещё не задан) и перезапустить bankservice
TELEGRAM_BOT_TOKEN=<token> docker compose up -d --no-deps --force-recreate bankservice

# 4. Состояние и логи
./scripts/demo.sh status
./scripts/demo.sh logs
```

> Без `TELEGRAM_BOT_TOKEN` Telegram-канал просто не запустится — это нормально для
> проверки сборки/тестов. Для живого демо токен обязателен.

## Запуск на своём устройстве (с нуля)

Требования: **Docker Desktop** (запущенный), **Java 21**, ~6 ГБ свободной RAM
под модель, ~5 ГБ диска.

### Вариант A — Ollama на хосте (рекомендуется, работает на macOS/Windows)

```bash
# 1. Склонировать и собрать (Gradle wrapper 9.8.2 скачается сам)
git clone <repo-url> && cd "hackathon proj"
cd bankService && ./gradlew build -x test && cd ..

# 2. Установить Ollama (https://ollama.com) и один раз скачать модель (~4,7 ГБ)
ollama pull qwen2.5:7b-instruct

# 3. Указать агенту хостовую Ollama
cat > .env <<'EOF'
LLM_BASE_URL=http://host.docker.internal:11434
# по желанию: TELEGRAM_BOT_TOKEN=<токен бота>
EOF

# 4. Поднять стек и дождаться готовности
docker compose up -d --build
docker compose logs -f bankservice   # ждём «Started BankServiceApplication» и «Веб-канал запущен»

# 5. Проверка
curl http://localhost:90/api/chat/conversations   # → 200, откройте http://localhost:90
```

> **Linux:** `host.docker.internal` из коробки не работает — добавьте в сервис
> `bankservice` в `docker-compose.yml` строку `extra_hosts: ["host.docker.internal:host-gateway"]`,
> или укажите IP хоста в docker-сети.

### Вариант B — всё в контейнерах (полностью автономно)

Ollama уже есть в compose (сервис `ollama`, порт наружу не публикуется — ADR-1):

```bash
# .env НЕ создаём — по умолчанию LLM_BASE_URL=http://ollama:11434
docker compose up -d --build

# Скачать модель В контейнер (один раз; нужен доступ к registry.ollama.ai из Docker)
docker compose exec ollama ollama pull qwen2.5:7b-instruct

docker compose logs -f bankservice   # дождаться старта
```

> На некоторых сетях pull из контейнера падает (`Error: EOF` — реестр недоступен).
> Тогда используйте вариант A. Проверить: `docker compose exec ollama ollama list`.

### Проверка, что LLM работает

В чате напишите что-нибудь свободным текстом («найди документы Ромашки»). Если
увидите «Сейчас не могу разобрать сообщение…» с причиной — агент честно скажет,
что именно не так (модель не загружена → `ollama pull …`; сервис не отвечает →
запустите Ollama). Подробности — в логах: `docker compose logs bankservice`.

### Тесты (Docker не нужен)

```bash
cd bankService && ./gradlew test   # embedded PostgreSQL 16, ~1274 теста
```

## Переключение режимов сбоев (для демо)

Режимы мока: `happy` (всё работает), `empty` (пустой поиск), `error500` (банк
отвечает 500), `flaky` (N-й вызов падает, следующий — OK, демо ретрая).

```bash
./scripts/demo.sh mode happy            # обычный сценарий
./scripts/demo.sh mode error500         # показать обработку 500
./scripts/demo.sh mode empty            # показать честный пустой поиск
./scripts/demo.sh mode flaky            # показать retry
./scripts/demo.sh mode error500 draft-confirm   # per-operation: падает только подтверждение
```

Переключение — минимальными действиями (env/конфиг, без правки кода): скрипт
перезапускает только `bankservice` с нужным `MOCK_MODE` / `SPRING_APPLICATION_JSON`.

## Что показать жюри

1. **Поиск** — «покажи транзакции за июль по аренде».
2. **Платёж + подтверждение** — «заплати 193000003 1200 рублей за поставку», затем
   «да» (исполняется) / «нет» (отменяется) / молчание 60 c (истекает, не уходит).
3. **Прогноз** — «спрогнозируй денежный поток»: цифры считает код, пробелы честно
   названы, модель только комментирует.
4. **Объяснимость** — «почему ты так решил?»: ответ собран из `trace_evidence`,
   факты API/пользователя/допущения разделены.
5. **Ошибка 500** — `mode error500`: агент не выдумывает данные, делает 1 retry и
   вежливо отказывает.
6. **Пустой поиск** — `mode empty`: «ничего не найдено» + предложение уточнить.
7. **Кэш NLU (Wave 5)** — `./scripts/demo.sh warmup` (прогрев), затем повтор/перефраз
   фразы → 0 вызовов тяжёлой модели (`./scripts/demo.sh metrics`: `llm_calls_saved` растёт);
   между пользователями кэш не переиспользуется; смена контрагента → детерминированный miss.

## Тесты

```bash
cd bankService
./gradlew test          # embedded PostgreSQL 16, Docker не нужен
```

Все тесты зелёные (70 тестов, 1 скип — Testcontainers без Docker). Тесты Wave 5
(NLU-кэш): `NluCacheStage1DbTest` (точный кэш), `NluCacheStage2DbTest` (fuzzy + валидация
слотов + идемпотентность), `NluCacheStage3DbTest` (LLM-валидатор + fallback).

## Админ-эндпоинты (демо)

- `POST /api/admin/mock/mode` — переключение режима мока **без рестарта** (только mock-профиль):
  `{"mode":"error500"}` или `{"mode":"happy","operation":"draft-confirm"}`; `GET` — текущее состояние.
- `GET /api/admin/cache/metrics` — снапшот метрик NLU-кэша (`cache_hit_rate`, `llm_calls_saved`).
- `POST /api/chat/messages` + `GET /api/chat/messages?chatId=...` — веб-канал (тот же `ChatChannel`, ADR-5).

## Мок-банк (отдельный сервис, порт 8100)

- `GET/POST /admin/mode` — режим `happy|empty|error500|flaky` (глобально/по операции), без рестарта.
- `POST /admin/latency {"minMs":500,"maxMs":2000}` — симуляция медленного банка (демо таймаутов).
- `POST /admin/reset` — сброс состояния (`mb_drafts`/`mb_payments`).
- Драфты и платежи **переживают рестарт** bankservice (персистентность в БД `mockbank`).
- Все команды — через `./scripts/demo.sh mode|latency|bank-reset`.

## Ключевые инварианты (не нарушать)

- Платёж уходит **только** при `ConfirmationState == GRANTED` (проверка в коде + CHECK в БД).
- Модель не вызывает API и не создаёт платёж — только классифицирует/извлекает/перефразирует.
- Только синтетические данные (фиксированный seed).
- LLM видит полный текст запроса как есть (ADR-11); защита — периметр (локальная модель).
- Пробелы данных фиксируются (`dataGaps`), не додумываются.