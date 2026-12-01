# План: отдельный мок-банк как HTTP-сервис (mockBank)

> **Статус:** план к реализации. Не начинать, пока не согласован.
> **Цель:** превратить мок-банк из in-process Spring-бина (`MockBankAdapter`) в
> **отдельный HTTP-сервис** `mockBank` (Spring Boot, Java 21), к которому bankService
> ходит по сети через новую реализацию `BankPort` — `HttpClientBankAdapter`.
> Это железно доказывает критерий §9.11 (готовность к реальному API): реальный банк =
> тот же HTTP-клиент с другим `base-url` + ключом.
>
> Связанные документы: `docs/TASK_MAP.md` (ADR-3, §9.11), `docs/CACHE_PLAN.md`,
> `contracts/**` (контракты и JSON Schema), `docs/DEMO.md`.

---

## 1. Зачем (проблема текущего состояния)

Сейчас «мок-банк» — это Spring-бин `bank/MockBankAdapter` **внутри** bankService:
- состояние (драфты, исполненные платежи) — **in-memory** (`ConcurrentHashMap`),
  теряется при каждом рестарте bankservice → демо-сценарий «перезапустили и
  проверили, что платёж на месте» невозможен;
- нет сети → ретраи/таймауты/реальный адаптер не проверяются на живом демо;
- переключение режимов сбоев — env/эндпоинт в bankservice, что странно звучит
  («банк переключает сам себя»).

Отдельный сервис закрывает всё это и усиливает защиту.

---

## 2. Архитектура

```
┌──────────────┐   HTTP (REST/JSON)   ┌──────────────────┐
│ bankService  │ ───────────────────► │  mockBank (:8100)│
│ HttpClientBank│ ◄─────────────────── │  Spring Boot      │
│ Adapter       │   Envelope<T> JSON   │  REST + Flyway    │
└──────┬───────┘                       └────────┬─────────┘
       │ JdbcTemplate (схема bankdb)            │ JdbcTemplate (схема mockbank)
       ▼                                        ▼
   Postgres 16 (порт 5442, одна БД, две схемы)
```

- **Один Postgres-контейнер**, две БД/схемы: `bankdb` (bankService, как сейчас) и
  `mockbank` (мок-банк). Проще для демо, чем второй PG-контейнер.
- **Сеть:** `mockBank` и `bankService` в одной сети `backend`; `bankService` видит
  `http://mock-bank:8100`. Порт `8100` **публикуем** на `127.0.0.1:8100` (нужен
  `demo.sh`/отладке; наружу `0.0.0.0` не светим).
- **LLM (Ollama)** не трогаем — мок-банк не ходит в LLM.

---

## 3. Структура репозитория (Gradle multi-module)

Текущий `bankService/` — это корень Gradle-проекта (`settings.gradle.kts`,
`rootProject.name = "bankService"`). Превращаем в multi-module **внутри** `bankService/`:

```
bankService/
  settings.gradle.kts            # include(":shared"), include(":mockBank") + root
  build.gradle.kts               # корневой (bankService) — зависит от :shared
  shared/                        # НОВЫЙ модуль :shared
    build.gradle.kts
    src/main/java/com/enerjy/bankService/shared/...
  mockBank/                      # НОВЫЙ модуль :mockBank (standalone Spring Boot)
    build.gradle.kts
    Dockerfile
    src/main/java/com/enerjy/bankService/mockbank/...
    src/main/resources/db/migration/...
```

> Если multi-module окажется слишком инвазивным (Gradle 9.8.2, Spring Boot 4.2.0),
> **fallback-вариант**: `mockBank/` как полностью отдельный Gradle-проект (свой
> wrapper), а общий код (`Envelope`, DTO, `ContractValidator`, `SyntheticDataGenerator`,
> `Contracts`) копируется 1:1. Менее DRY, но нулевой риск для сборки bankService.
> **Решение по ходу:** сначала пробуем multi-module; если сборка ломается — fallback.

### 3.1 Модуль `:shared` (что выносим)
Переносим (с сохранением пакета `com.enerjy.bankService.bank.*`, чтобы не ломать
импорты в bankService — либо меняем пакет на `...shared.bank.*` и правим импорты):
- `Envelope`, `ErrorDto`, `ErrorCode`, `DraftStatus`;
- DTO: `TransactionDto`, `SearchTransactionsRequest/Response`, `PaymentDraftDto`,
  `CreateDraftRequest`, `ConfirmPaymentRequest/Response`, `CancelDraftRequest/Response`,
  `ForecastRequest`, `ForecastResponse` (+ `Period`, `DataGap`);
- `ContractValidator`, `Contracts`, `SyntheticDataGenerator`.

Зависимости `:shared`: `spring-boot-starter` (для `@Component`/логирования),
`jackson`, `json-schema-validator`. **Без** web/DB — чистая доменная логика.

### 3.2 Модуль `:mockBank` (standalone)
- `build.gradle.kts`: `org.springframework.boot`, `spring-boot-starter-webmvc`,
  `spring-boot-starter-jdbc` (или data-jpa), `flyway-core` + `flyway-database-postgresql`,
  `postgresql`, `project(':shared')`.
- Главный класс `MockBankApplication` (`@SpringBootApplication`,
  `@ConfigurationPropertiesScan`).
- `application.properties`: `server.port=8100`, datasource на `mockbank`,
  `spring.jpa.hibernate.ddl-auto=validate`, `spring.flyway.locations=classpath:db/migration`.

---

## 4. REST-контракты (по существующим схемам `contracts/ops/*`)

Все запросы/ответы валидируются `ContractValidator` (вход + выход), конверт `Envelope<T>`.

| Метод | Путь | Схема запроса | Схема ответа |
|---|---|---|---|
| POST | `/transactions/search` | `ops/transactions-search-request.schema.json` | `ops/transactions-search-response.schema.json` |
| POST | `/payments/drafts` | `ops/draft-create-request.schema.json` | `ops/draft-create-response.schema.json` |
| POST | `/payments/drafts/{id}/confirm` | `ops/draft-confirm-request.schema.json` | `ops/draft-confirm-response.schema.json` |
| POST | `/payments/drafts/{id}/cancel` | `ops/draft-cancel-request.schema.json` | `ops/draft-cancel-response.schema.json` |
| POST | `/forecast` | `ops/forecast-get-request.schema.json` | `ops/forecast-get-response.schema.json` |

- Ошибки — `response.error.json` / `response.conflict.json` из соответствующей
  папки контракта, сообщения **дословно** из fixtures (как сейчас в моке).
- `requestId` — генерируется на каждый ответ; `ts` — `Instant.now()`.
- HTTP-статус: `OK/EMPTY/PARTIAL` → 200; `UPSTREAM_ERROR` с `VALIDATION` → 400;
  `CONFLICT` → 409; `UPSTREAM_500/TIMEOUT` → 502/504 (клиент всё равно читает конверт).

### 4.1 Идемпотентность (как у настоящего банка)
- `POST /payments/drafts/{id}/confirm` принимает заголовок **`Idempotency-Key`**.
- Ключ дедуплицируется в `mb_payments.idempotency_key` (UNIQUE): повторный confirm с
  тем же ключом → **тот же** `paymentId`, без второго исполнения.
- Confirm отменённого/погасшего драфта → `CONFLICT` (fixture, 409).

---

## 5. Персистентность (Flyway, БД `mockbank`)

Миграция `V1__mock_bank.sql`:

```sql
-- 500 синтетических транзакций (сидируются при старте, fixed seed)
CREATE TABLE mb_transactions (
  txn_id TEXT PRIMARY KEY,
  ts TIMESTAMPTZ NOT NULL,
  amount_minor BIGINT NOT NULL,
  currency CHAR(3) NOT NULL,
  direction TEXT NOT NULL,           -- IN|OUT
  counterparty_name TEXT NOT NULL,
  counterparty_unp TEXT,
  category TEXT,
  account_id TEXT NOT NULL,
  status TEXT NOT NULL
);
CREATE INDEX ix_mb_txn_account_ts ON mb_transactions (account_id, ts);

-- драфты (переживают рестарт)
CREATE TABLE mb_drafts (
  id UUID PRIMARY KEY,
  session_id UUID,
  status TEXT NOT NULL,              -- DRAFT|AWAITING_CONFIRMATION|CONFIRMED|EXECUTED|REJECTED|CANCELLED|EXPIRED
  account_id TEXT, amount_minor BIGINT, currency CHAR(3),
  recipient_unp TEXT, recipient_name TEXT, purpose TEXT,
  idempotency_key UUID,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  expires_at TIMESTAMPTZ
);

-- исполненные платежи (идемпотентность банка)
CREATE TABLE mb_payments (
  payment_id TEXT PRIMARY KEY,
  draft_id UUID NOT NULL,
  idempotency_key UUID NOT NULL UNIQUE,   -- дедуп
  status TEXT NOT NULL,                    -- EXECUTED
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
```

- Сидирование `mb_transactions` — идемпотентно: `INSERT ... WHERE NOT EXISTS`
  (или проверка `count(*)==0`) при старте приложения (`ApplicationRunner`).
- Генератор — `SyntheticDataGenerator` из `:shared` (тот же seed 0x5EED42, что и в
  bankService → транзакции в моке и в тестах совпадают).

---

## 6. Режимы сбоев + админ-API

`MockBankProperties` (`@ConfigurationProperties("mockbank")`):
- `mode: HAPPY|EMPTY|ERROR500|FLAKY` (глобально);
- `operations: { search: ..., draft-create: ..., ... }` (per-operation, приоритет);
- `flakyFailures: int` (N первых вызовов операции → 500, следующий → OK);
- `latency: { minMs, maxMs }` (случайная задержка в диапазоне — демо таймаутов).

Админ-эндпоинты (для демо, без рестарта):

| Метод | Путь | Тело |
|---|---|---|
| GET | `/admin/mode` | текущий режим + per-operation |
| POST | `/admin/mode` | `{"mode":"error500"}` или `{"mode":"happy","operation":"draft-confirm"}` |
| POST | `/admin/latency` | `{"minMs":500,"maxMs":2000}` |
| POST | `/admin/reset` | сброс `mb_drafts`/`mb_payments` (транзакции не трогаем) |

> `EMPTY` осмыслен только для поиска (как сейчас); `FLAKY` — счётчики на операцию.

---

## 7. bankService: новый адаптер + проводка

### 7.1 `HttpClientBankAdapter implements BankPort`
- Пакет `bank/http/`. `java.net.http.HttpClient` с connect-таймаутом.
- На каждый вызов: сериализует DTO-запрос в JSON, `POST` на `base-url + путь`,
  читает `Envelope<T>`-ответ, **валидирует по схеме** (через `ContractValidator` из `:shared`).
- **Ошибки не бросаются** — сетевой сбой/таймаут/5xx → `Envelope.UPSTREAM_ERROR`
  с `ErrorCode` (`UPSTREAM_500`/`TIMEOUT`), чтобы политика ретраев осталась в оркестраторе.
- `Idempotency-Key` для confirm — берётся из `ConfirmPaymentRequest`
  (или генерируется, если в контракте нет; свериться со схемой).
- `base-url` — `MockBankProperties.baseUrl` (новый класс, `mock-bank.base-url`,
  дефолт `http://mock-bank:8100`), таймаут — `mock-bank.timeout` (ISO-8601).

### 7.2 Проводка профиля
- Профиль `mock` → бин `HttpClientBankAdapter` (вместо `MockBankAdapter`).
- `MockBankAdapter`: **снять** `@Component`/`@Profile("mock")` (класс остаётся как
  in-memory fake для существующих тестов — ~20 тестов его конструируют вручную).
- `BankConfig.contracts(...)` в bankService: `HttpClientBankAdapter` тоже валидирует по
  схемам, поэтому `Contracts` в bankService **остаётся** (тот же каталог `contracts/`,
  который уже монтируется в контейнер).
- `bank/MockAdminController` — **удалить** (переключение режимов уезжает в мок-банк).
- `MockProperties` в bankService — оставить только `contractsPath` (для `Contracts`),
  остальное (`mode/operations/flakyFailures`) уходит в мок-банк; если что-то ещё
  ссылается — почистить.

### 7.3 Конфиг
`application.properties` (bankService):
```
mock-bank.base-url=${MOCK_BANK_BASE_URL:http://mock-bank:8100}
mock-bank.timeout=${MOCK_BANK_TIMEOUT:PT5S}
```
`docker-compose.yml`: `bankservice` получает `MOCK_BANK_BASE_URL`, зависит от
`mock-bank` (`condition: service_healthy`).

---

## 8. docker-compose

Добавить сервис `mock-bank`:
```yaml
mock-bank:
  build:
    context: ./bankService/mockBank   # или корень multi-module
  restart: unless-stopped
  environment:
    SERVER_PORT: "8100"
    SPRING_DATASOURCE_URL: jdbc:postgresql://postgres:5442/mockbank
    SPRING_DATASOURCE_USERNAME: ${POSTGRES_USER:-bankuser}
    SPRING_DATASOURCE_PASSWORD: ${POSTGRES_PASSWORD:-bankpass}
    SPRING_JPA_HIBERNATE_DDL_AUTO: validate
    MOCKBANK_MODE: ${MOCKBANK_MODE:-happy}
  ports:
    - "127.0.0.1:8100:8100"     # наружу только localhost (demo.sh/отладка)
  depends_on:
    postgres: { condition: service_healthy }
  networks: [backend]
```
- `bankservice`: `depends_on: mock-bank: { condition: service_healthy }`,
  `MOCK_BANK_BASE_URL: http://mock-bank:8100`.
- `postgres`: создать БД `mockbank` (через `POSTGRES_DB` не выйдет для двух БД —
  добавить init-скрипт `docker-entrypoint-initdb.d/02-mockbank.sql` с `CREATE DATABASE mockbank`).

---

## 9. Тесты

- **Существующие** юнит/DB-тесты bankService — **не ломаются**: `MockBankAdapter`
  остаётся как in-memory fake (конструируется вручную в тестах).
- **`mockBank` модуль:**
  - `MockBankApiTest` (`@SpringBootTest(webEnvironment=RANDOM_PORT)` + TestClient):
    каждый эндпоинт валиден по схеме; режимы happy/empty/error500/flaky;
    идемпотентность confirm (один paymentId); CONFLICT на отменённый драфт;
    latency (задержка срабатывает); `/admin/reset`.
  - `MockBankPersistenceTest` (embedded PG, как в bankService): сидирование 500
    транзакций; драфт/платёж переживают «рестарт» (новый контекст на той же БД).
- **bankService:**
  - `HttpClientBankAdapterTest` — поднимает реальный `mockBank` контекст на
    `RANDOM_PORT`, `HttpClientBankAdapter` ходит по сети: OK/EMPTY/ERROR500 конверты,
    сетевой сбой → `UPSTREAM_ERROR` (не исключение), идемпотентность.
  - `SpringWiringDbTest` (профиль mock) — теперь поднимает `HttpClientBankAdapter`
    (нужен mock-bank; в CI — через Testcontainers или embedded, или `@Disabled` без сети).

> Тесты embedded-PG (zonky) уже настроены в bankService — переиспользуем подход в mockBank.

---

## 10. Demo / документация

- `scripts/demo.sh`:
  - `mode <mode> [op]` → `POST http://localhost:8100/admin/mode` (без рестарта!);
  - новые: `latency <minMs> <maxMs>`, `bank-reset`;
  - `up` поднимает и `mock-bank`.
- `scripts/verify-app.sh`: расширить — проверить `/admin/mode` мок-банка, сценарий
  «рестарт bankservice → платёж на месте».
- `docs/TASK_MAP.md`: обновить **ADR-3** (мок = отдельный сервис + HTTP-клиент),
  §9.11 (готовность к реальному API — теперь через сеть), §6 (мок-слой).
- `docs/DEMO.md`: новый шаг «устойчивость к рестарту» + переключение режима через мок-банк.
- `README.md`: добавить сервис `mock-bank` в стек, команды.

---

## 11. Порядок реализации ( чек-лист )

1. [ ] **Каркас multi-module**: `:shared` (перенос DTO/Envelope/ContractValidator/
   SyntheticDataGenerator/Contracts), `:mockBank` (пустой Spring Boot), корневой
   bankService зависит от `:shared`. Сборка `./gradlew build -x test` зелёная.
2. [ ] **mockBank: Flyway + сидирование** `mb_transactions` (500, fixed seed).
3. [ ] **mockBank: REST-эндпоинты** (5 операций) + валидация по схемам + конверт + ошибки из fixtures.
4. [ ] **mockBank: идемпотентность** confirm (`Idempotency-Key`, `mb_payments`), CONFLICT.
5. [ ] **mockBank: режимы + latency + админ-API** (`/admin/mode|latency|reset`).
6. [ ] **bankService: `HttpClientBankAdapter`** + проводка профиля `mock`; снять
   `@Component` с `MockBankAdapter`; удалить `MockAdminController`; конфиг `mock-bank.*`.
7. [ ] **docker-compose**: сервис `mock-bank`, БД `mockbank`, healthcheck, сеть, порт 8100.
8. [ ] **Тесты**: `MockBankApiTest`, `MockBankPersistenceTest`, `HttpClientBankAdapterTest`;
   существующие тесты зелёные.
9. [ ] **demo.sh / verify-app.sh / доки** (ADR-3, §9.11, DEMO, README).
10. [ ] **Полный прогон**: `./gradlew test` + `scripts/verify-app.sh` на новом стеке +
    сценарий рестарта.

---

## 12. Риски и решения

| Риск | Митигация |
|---|---|
| Multi-module ломает Gradle 9.8.2 / Spring Boot 4.2.0 | Fallback: отдельный Gradle-проект + копирование `:shared`-кода |
| RAM демо-машины (Ollama 5-6 GB + 2 JVM) | `-Xmx` для mockBank ~256-384 MB; mockBank лёгкий (без JPA, JdbcTemplate) |
| Двойная БД в одном PG | init-скрипт `CREATE DATABASE mockbank`; healthcheck |
| Существующие тесты зависят от `MockBankAdapter` | Класс остаётся (in-memory fake), снимаем только Spring-бин |
| `Contracts` в двух сервисах | `:shared` — один класс, оба используют; путь `contracts/` монтируется в оба контейнера |

---

## 13. Открытые вопросы (решить по ходу)

- [ ] `Idempotency-Key` для confirm: есть ли в `ConfirmPaymentRequest`/схеме? Если нет —
      генерировать в адаптере (UUID на драфт) и прокидывать заголовком.
- [ ] Имя пакета `:shared`: сохранить `...bank.*` (меньше правок) или `...shared.bank.*`
      (чище)? — по умолчанию сохраняем `...bank.*`.
- [ ] Публиковать ли `8100` на `0.0.0.0` для жюри с другой машины? — по умолчанию
      `127.0.0.1` (безопаснее), при необходимости поменять.