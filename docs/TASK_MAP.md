# Карта задачи: AI-агент для ИП на мок-API банка

> **Назначение файла.** Это единая точка входа в контекст задачи. Если новая сессия
> начинается с нуля — прочитай этот файл целиком, он описывает: что строим, какие
> решения уже приняты (и почему), что сделано, что делать дальше и как себя проверять.
> Обновляй статусы волн по мере работы: `[ ]` → `[~]` в работе → `[x]` готово.
>
> Последнее обновление: 2026-12-02.

---

## 1. Что строим (кратко)

Банковский AI-агент-симуляция для предпринимателя (ИП). Работает с запросами на
естественном языке:

- **поиск транзакций** по счёту/периоду/контрагенту;
- **подготовка платежа** с явным подтверждением (без «да» — платёж НЕ уходит);
- **финансовый прогноз** с явным указанием пробелов в данных;
- **обработка ошибок** (500 от «банка», пустой результат) и неоднозначностей;
- **объяснимость** («почему ты так решил?») — факты из API явно отделены от допущений.

Реального API банка **нет** — весь слой данных эмулируется моком. При появлении
реального API меняется только адаптер, контракты и ядро не трогаются.

**Стек (уже есть в репо):** Spring Boot (Java, Gradle Kotlin DSL) `bankService`,
PostgreSQL 16 (порт 5442, docker-compose), React/Vite frontend `tsService`,
канал Telegram (`TelegramChatChannel`), nginx-проксирование на порт 90.

---

## 2. Принятые архитектурные решения (ADR — менять только с обсуждением)

| # | Решение | Выбрано | Почему |
|---|---------|---------|--------|
| ADR-1 | Где LLM | **Локальная модель** (Ollama/vLLM, контейнер в docker-compose рядом с backend) | Данные не покидают контур; тривиально обосновать на демо запрет «банковские данные в публичные облака» |
| ADR-2 | Где оркестратор агента | **Внутри bankService** (Spring Boot уже держит чат, БД, API) | Меньше сервисов, проще демо и трейс |
| ADR-3 | Мок-API банка | **Отдельный HTTP-сервис `mockBank`** (Spring Boot, порт 8100, БД `mockbank`); bankService ходит к нему через `HttpClientBankAdapter` (профиль `mock`). Режимы сбоев (500/empty/flaky) + latency — в мок-банке (админ-API без рестарта). Реальный API = тот же `HttpClientBankAdapter` с другим `base-url` + ключом. `MockBankAdapter` остаётся in-memory fake для тестов | Нет сети в старом варианте → нельзя было проверить ретраи/таймауты/реальный адаптер; отдельный сервис даёт персистентность (драфты/платежи переживают рестарт) и железно доказывает готовность к реальному API (§9.11). Детали: `docs/MOCK_BANK_PLAN.md` |
| ADR-4 | Схема БД | **Flyway-миграции**, `spring.jpa.hibernate.ddl-auto=validate` (сменить с текущего `update`) | Нужны JSONB, partial index, чек-констрейнты — Hibernate это не умеет; история схемы читаема |
| ADR-5 | Каналы чата | **Всё поверх интерфейса `ChatChannel`/`MessageHandler`.** Telegram — первая реализация (уже подключён). React позже подключается поверх того же интерфейса | Требование пользователя: функциональность пишется один раз под интерфейс, веб — только новая «шкурка» |
| ADR-6 | Подтверждение платежа | **Таймер молчания 5 минут, настраиваемый** (`@Scheduled` джоба; в demo-профиле короче). `SILENT_TIMEOUT` → платёж не уходит | Явное подтверждение — инвариант; повисшие сессии в живом демо недопустимы |
| ADR-7 | Прогноз | **Гибрид**: код считает цифры (агрегаты, скользящие средние, тренд, dataGaps), модель только оформляет текст и пишет «каветы» | Цифры из модели = галлюцинации; код-порядок гарантирует воспроизводимость |
| ADR-8 | Язык | **Русский** — карта задачи, комментарии, диалоги агента | Команда русскоязычная, документ для внутреннего контекста |
| ADR-9 | ~~Механизм линта маскирования~~ | **ОТМЕНЁН (ADR-11):** линт и маски удалены | Устарел после пересмотра политики данных LLM (ADR-11) |
| ADR-11 | Данные пользователя в промпте LLM | **Полный текст запроса отправляется в LLM КАК ЕСТЬ, без масок/заглушек** (ни IBAN, ни УНП, ни суммы не заменяются). Защита — периметром, а не содержимым: модель локальная (ADR-1), Ollama во внутренней сети compose, наружу не публикуется; `LlmClient` — единственная точка вызова; публичные облачные LLM не вызываются архитектурно | Пользователь пишет УНП/IBAN/суммы в произвольных форматах — регэкс-маскирование гарантированно пропускает часть вариантов → ложная защищённость + ухудшенный разбор. Детали: `docs/CACHE_PLAN.md` §2. Условие возврата масок — только при появлении облачной LLM |
| ADR-10 | Локальная модель (закрытый вопрос §8, Wave 3) | **Ollama + `qwen2.5:7b-instruct`** (квантование по умолчанию Q4_K_M, ~4.7 GB диска / ~5-6 GB RAM) | Компактная мультиязычная модель с хорошим русским; влезает в RAM демо-машины; ADR-1 соблюдён — контейнер во внутренней сети compose, порт наружу не публикуется. Смена модели = переменная `LLM_MODEL`, код не трогается |
| ADR-12 | Переориентация на API из архива (2026-12-02) | **Новый слой рядом со старым, а не замена.** В `mockBank` добавляются эндпоинты архива (`/api/v1/clients/{id}`, `/counterparties`, `/accounts/{acc}/balance`, `/documents`, `POST/PATCH/sign`); старые 5 эндпоинтов (`transactions.search`, `payments.drafts*`, `forecast`) остаются нетронутыми. В `bankService` — новый `BankApiPort` + `HttpBankApiAdapter` (профиль `mock`) + in-memory fake для тестов; старый `BankPort` остаётся для регрессии. | Нельзя ломать работающие функции (п. Stage 3). У архива нет истории транзакций, поэтому старый поиск/прогноз нечем заменить; прогноз остаётся на старой синтетике (ADR-7) — это честно и воспроизводимо. Новый слой изолирован, реальный API = замена `base-url` в `HttpBankApiAdapter` |
| ADR-13 | Инвариант 1 для подписания документа | **`POST .../sign` вызывается только из `onGranted` после `ConfirmationState == GRANTED`.** Добавлены `document_draft` + `document_confirmation` (зеркало `payment_draft/confirmation`), partial unique index на одну GRANTED, CHECK `state='GRANTED' OR bank_document_id IS NULL`, TTL-джоба закрывает и документные подтверждения. | Тот же автомат «да/нет/молчание по TTL» (ADR-6), без второго механизма. Подпись физически невозможна без явного «да» — гарантия в коде и в БД |
| ADR-14 | Реквизиты документа и статусы | **Контрагент — только из справочника клиента** (сопоставление по УНП точно / имени регистронезависимой подстрокой); счёт списания — из счетов клиента; нет/несколько совпадений → уточняющий вопрос, документ не создаётся. Клиент сессии — слот `clientId`, иначе `bank.api.default-client-id` (2000000020) с пометкой ASSUMPTION. `customerCreatorId/signerId` — демо-константа 30700047; `signType=GOS_ECP`, signature — Base64-заглушка. Статусы: 17000 Черновик, 17020 Принят банком, 17041 Исполнен, 17040 Отклонен (id Отклонен — допущение, в архиве только имя). `sign` переводит в 17020 и сразу «исполняет» (17041) в моке, история пишется в `mb_document_status_history`; админ-эндпоинт умеет перевести в Отклонен. | Не выдумывать реквизиты — требование ТЗ. Мгновенное исполнение нужно, чтобы демо-сценарий «да → Исполнен» был детерминирован; полная цепочка при этом сохраняется в истории |
| ADR-15 | Данные ×10 и seed | **Новый фиксированный seed `0xBA2C2026L`** (старый `0x5EED42` не меняется). Генератор в `:shared` читает дословные fixtures архива и детерминированно досоздаёт до ≈80 клиентов, ≈150 контрагентов, документы ≈10× корпуса; результат коммитится в `bank-api/generated/`, два запуска побайтно равны. | Воспроизводимость демо и проверяемость; старые тесты/данные не затронуты |

**Stage 4 — примечания (2026-12-02).** (1) IBAN генерации — шаблон архива
`BY\d{2}BPSB3012` + 16 цифр, ровно 28 символов (контрагенты — та же база с другим
диапазоном номеров). (2) Добор неровностей Этапа 1 — единообразно, только в
`bank-api/generated/`, fixtures остаются дословными: 2000000022 — добавлена строка
баланса на счёт `BY66…` из «Клиенты список»; 2000000024 — доборны счёт+баланс,
`type.id=2` (по `nameShort=ИП`); 2000000033 — 2 доборных контрагента CP-151/CP-152
в его справочнике + документы из общего пула; 2000000034 — доборны счёт+баланс и
`branch.bic=BPSBBY2X`. В мерже `BankApiDataset` generated-записи по тем же id
побеждают fixtures — API отдаёт согласованные данные, исходные docx-значения
не изменяются. (3) Тест `MockBankBankApiTest` обновлён под новые константы
генерации (IBAN/номер исполненного документа) — тест-фикстура, не ослабление.
| ADR-16 | Граница LLM для новых данных | **В LLM уходит только текст пользователя** (ADR-11), ответы API (клиенты/счета/балансы/документы) в промпт не попадают. Модель классифицирует intent и извлекает слоты; все реквизиты подставляет код из `BankApiPort`, каждое поле помечается `FactSource`. | Инвариант 4/2: API-факты не уходят в модель и не выдумываются моделью |
| ADR-17 | Нечёткий поиск по неполному запросу (2026-12-02) | **Границы фичи:** новый intent `FIND_ANYTHING` — только поиск, read-only: ничего не создаёт, не изменяет, не подписывает. **Модель:** тот же один constrained-JSON вызов `NluExtractor` расширяется слотами `searchQuery` + `searchVariants` (варианты «как ещё может называться» — только из текста пользователя: склонения, аббревиатуры, уточнения; без выдумывания данных — ADR-16). Фолбэк без модели/без вариантов — один прямой LIKE по `searchQuery`. **Поиск:** новый эндпоинт мок-банка `POST /api/v1/search` с `ILIKE '%…%'` в SQL (включая values JSONB `attributes` документов) + локальный ILIKE по `payment_draft`/`document_draft` в bankService; мерж результатов делает код, каждая находка помечена источником (банковская/локальная). **Поисковые поля:** документы — назначение, номер, контрагент, УНП контрагента, счёт/банк контрагента, DOC_REFERENCE; платежи/драфты — получатель, УНП получателя, назначение, счёт; контрагенты — имя, УНП, номер счёта, банк; клиенты — имя, УНП; счета — номер. **Выдача:** 1 совпадение → сразу ответ с FactSource; 2–8 → нумерованный список + клавиатура кнопок; >8 → первые 8 кнопок + «…и ещё N — уточните запрос»; 0 → честное «не нашёл» + подсказка (не выдумывать). **Мост «оркестратор → клавиатура»:** оркестратор возвращает структурированный ответ {текст + кнопки} через новый тип результата, каналы рендерят сами: web — `chat_message.keyboard_json`, telegram — reply-keyboard (label кнопки = её текст); оркестратор каналов не знает (ADR-5). **Выбор:** `chat_session.pending_step = search.pick:<matchRef>` — по аналогии с `document.sign:<draftId>:<confirmationId>`; выбор (reply-текст или callback) возвращает пользователя в сценарий с выбранной сущностью (документ → статус, контрагент → реквизиты, платёж → статус драфта); TTL — обычный. **Судьба старых интентов:** не ломаются — `FIND_ANYTHING` добавляется, существующие intent'ы/порты/эндпоинты не изменяются; точные запросы (номер документа, точный УНП) по-прежнему обрабатываются старым путём. | Инварианты: модель не ищет в БД и не вызывает API (только извлекает варианты из текста, инвариант 2); API-данные в LLM не уходят (ADR-16); подписание только после GRANTED — поиск инвариант 1 не трогает; всё поверх `ChatChannel` (ADR-5) |

### ADR-17 — детали реализации Этапа 2 (2026-12-02)

**Где что лежит.** DTO поиска — в `:shared` `bank/api/UniversalSearchRequest|Response|Matches`
(форма ответа `{matches:[{entityType,id,title,fields}]}` — по схемам Этапа 1);
эндпоинт — `POST /api/v1/search` в `mockBank/api/BankApiController` (guard через
`MockModeService`, per-operation ключ `universal-search`, EMPTY → пустой `matches`,
ERROR500/FLAKY → 500, пустой `q` → 400 в формате архива; некорректное тело → 400).
ILIKE-запросы — `BankApiRepository.searchDocuments/Counterparties/Clients/Accounts`.

**Регистронезависимость без зависимости от локали БД.** Embedded PG сидирует кластер
с locale C: `ILIKE` не сворачивает кириллицу («ромашк» не находил «Ромашка»), а реальные
кластеры имеют разные локали. Решение: обе стороны сравнения приводятся к нижнему
регистру в самом SQL — `translate(lower(expr), 'АБВГ…Ё', 'абвг…ё') ILIKE translate(lower(?), …)`
(хелперы `UniversalSearchMatches.fold/likePattern`, один источник для мок-банка и
локального поиска). Оператор `ILIKE '%…%'` в SQL сохранён, как в ТЗ.

**Банк-слой.** `BankApiPort.OP_UNIVERSAL_SEARCH = "bankapi.search.universal"` +
`universalSearch(...)`; `HttpBankApiAdapter` — POST с JSON-телом, ответ валидируется
`universal-search-response.schema.json`, каждый вызов — в `trace_api_call`; 4xx/5xx —
через общий `parseError` (пустой q → 400 `BAD_REQUEST`). In-memory fake
(`testsupport/InMemoryBankApiAdapter`) — та же семантика поверх того же
`BankApiDataset` (+ инъекция сбоя через `failNext/failAlways(OP_UNIVERSAL_SEARCH)`).

**Локальный поиск и мерж.** `agent/search/`: `LocalSearchService` — ILIKE по
`payment_draft` (получатель, УНП, назначение, счёт) и `document_draft` (контрагент,
УНП, назначение, номер, счёта) через `JdbcTemplate`;
`UniversalSearchService` — банк + локально, дедупликация по (source, entityType, id),
лимит ≤ 50; находка = `SearchHit{entityType, id, title, fields, source}` — источник
`SearchSource.BANK|LOCAL` уйдёт в FactSource на Этапе 3. Локальные типы —
`PAYMENT_DRAFT`/`DOCUMENT_DRAFT` (в запрос мока не входят). Ошибка банка не глушит
локальные находки: `SearchResult.error` сообщается наверх для честного отказа.

**Тесты.** `mockBank/MockBankUniversalSearchTest` (HTTP, embedded PG, 15 кейсов:
частичное слово/регистр, поиск по номеру, DOC_REFERENCE, назначению, контрагенту,
УНП/счёту/банку контрагента, много/0 совпадений, лимит, фильтр entityTypes,
пустой q/пустое тело/битый JSON → 400, режимы empty/error500/flaky) и
`agent/search/UniversalSearchServiceDbTest` (embedded PG, fake: все типы сущностей,
локальные черновики с пометкой LOCAL, мерж, дедупликация счета, лимит, сбой банка).

### ADR-17 — детали реализации Этапа 3 (2026-12-02)

**NLU (тот же один вызов).** Промпт `nlu-system.md` дополнен интентом
`FIND_ANYTHING` и слотами `searchQuery` + `searchVariants` (массив 2–5 строк —
«как ещё может называться»; строится только из слов сообщения — ADR-16, пример
в промпте). `NluExtractor`: `FIND_ANYTHING` в `KNOWN_INTENTS`; массив из вывода
модели склеивается в один строковый слот через `\n` — так варианты едут и через
кэш NLU (`nlu_cache_user.slots` — плоская карта строк).

**Оркестратор.** `AgentOrchestrator.onFindAnything`: варианты = `searchQuery` +
`searchVariants` (дедупликация без учёта регистра; без модели/без вариантов —
фолбэк: один прямой поиск по `searchQuery`/сырому тексту, ровно 1 вызов).
Поиск — `UniversalSearchService` (банк + локальные черновики, Этап 2), на 5xx —
1 честный повтор; совпадения мержатся дедупликацией по (source, entityType, id).
Выдача: 1 → `describeHit` сразу (документ → статус, контрагент → реквизиты,
платёж/драфт → статус; только поля находки); 2–8 → нумерованный список +
кнопки + `pending_step = search.pick:<batchId>` + `AWAITING_CLARIFICATION`;
>8 → 8 кнопок + «…и ещё N — уточните запрос» (PICK_BUTTON_LIMIT = 8); 0 →
честное «не нашёл» + подсказки; ошибка банка без локальных находок → честный
отказ.

**Мост клавиатуры и выбор.** Новый тип результата `AgentReply{текст + кнопки}`
(`Button{id,label,payload}`): `handle/handleText` сохранены (строковые), новые
`handleReply/handleTextReply` — структурированные. Каналы рендерят сами (ADR-5):
web — кнопки в `chat_message.keyboard_json` (callback payload
`search.pick:<batchId>:<seq>`, мост в `AgentAssistantEngine`, включая
`/messages/callback` → `handlePickCallback`); Telegram — reply-keyboard через
новую перегрузку `MessageSender.send(chatId, text, labels)` (label = текст
кнопки; каналы без клавиатур наследуют игнор). Reply-путь — детерминированный
bypass `resolvePendingPick` в `handleTextReply`: номер из списка или fold-равенство
label — без модели; мимо вариантов — обычный NLU.

**Хранение пакета и TTL.** Таблица `search_offer` (V6: batch_id, session_id,
seq, entity_type, entity_id, source, title, fields JSONB, created_at; UNIQUE
(batch_id, seq)) — поля находки хранятся, чтобы ответ после выбора был полным.
Выбор → `describeHit` выбранной сущности + сброс ожидания. TTL выбора — тот же
`payment.confirmation.ttl`: `ConfirmationSweepJob.sweepExpiredConfirmations`
вызывает `SearchOfferRepository.sweepExpiredPicks` (сброс сессий с истёкшим
`search.pick`); при попытке выбора истёкшего пакета — честное сообщение и
сброс сессии.

**Трейс.** Варианты — `slot.searchVariants` LLM_INFERENCE (origin llm:nlu /
cache:<level>), `searchQuery` и фолбэк-текст — USER_INPUT; находки —
`search.hit` API_FACT c origin `api_call:bankapi.search.universal:<id>` (банк)
или `local:<type>:<id>` (локальные), предложение — `search.offered`; выбор —
`search.picked` USER_INPUT (message origin).

**Кэш NLU.** `FIND_ANYTHING` со слотами пишется в кэш пользователя по обычному
правилу §4; `NluCache.validateSlots` дополнительно требует presence `searchQuery`
кандидата в новом тексте (без сверки с user_entities — поисковое слово не
сущность): смена запроса → детерминированный miss, варианты не переиспользуются.

**Совместимость.** Старые интенты/порты/эндпоинты не тронуты; старые конструкторы
оркестратора и `ConfirmationSweepJob` в тестах оставлены (новые параметры —
с перегрузками); `Intent.FIND_ANYTHING` добавлен в enum (switch в dispatch
исчерпывающий — компилятор требует обработчик).

### ADR-17 — детали реализации Этапа 4 (2026-12-02)

**E2E-тесты (`FindAnythingE2eTest`, embedded PG, faked LlmClient).** Полный
сценарий «найди платёж белтрансу»: 1 constrained-JSON вызов NLU → варианты
(«белтрансу/белтранс/белтрансгаз») → оба сидированных черновика найдены →
2 нумерованные кнопки → выбор reply-кнопкой (label = название находки) → ответ
по сущности со статусом; FactSource-разметка проверяется по `trace_evidence`
(`search.hit` API_FACT, `search.picked` USER_INPUT, `slot.searchVariants`
LLM_INFERENCE, `slot.searchQuery` USER_INPUT). Ретраи: 500 на первом вызове →
успех на повторе (ровно 2 вызова поиска); 500 оба раза → честный отказ «не
ответил… даже после повторной попытки» ровно после 2 вызовов. Нюанс: отказ
возможен только при нуле локальных находок — черновики отвечают и при сбое
банка (это поведение Этапа 2, не баг). Выбор документа из кнопок (label = номер
документа из полей находки) → статус из полей; последующий интент
`DOCUMENT_STATUS` по номеру работает через API. Сценарии «одно совпадение
сразу», «ноль — честно», TTL молчания и sweep — в `FindAnythingDbTest`.

**Инварианты (`ModelBoundaryTest`, структурный тест по исходникам).**
(1) Модель не ищет в БД и не вызывает API (инвариант 2): файлы `agent/nlu/*` и
`agent/llm/*` не содержат ссылок на `BankApiPort`/`BankPort`/
`UniversalSearchService`/`LocalSearchService`/`JdbcTemplate`/`BankApiDataset`;
прямой HTTP (`java.net.http`/`HttpClient`/`RestTemplate`/`WebClient`) — только
в `agent/llm` (модель), `bank` (адаптеры) и `chat/telegram` (Bot API канала);
Ollama-эндпоинт (порт 11434) — только в `agent/llm`; вызовы
`UniversalSearchService`/`OP_UNIVERSAL_SEARCH` — только оркестратор,
поисковый слой и `bank/api`. (2) Данные API не в промптах (ADR-16/ADR-11):
ни один УНП/IBAN из `bank-api/generated` не встречается в `prompts/*.md`,
`PromptTemplates` и `NluExtractor` (значения извлекаются из generated-JSON
регэкспами — тест упадёт при утечке любых реквизитов). (3) Подписание только
после GRANTED (инвариант 1) — прежние тесты (`DocumentFlowDbTest`,
`PaymentFlowDbTest`, CHECK в БД V2/V6) зелёные.

**Регрессия 2026-12-02 (`./gradlew test`).** 1257 тестов, 0 падений, 1 скип
(`BankServiceApplicationTests` — требует живую БД/Docker, skip по
enabled-условию; компенсация — DB-тесты на embedded PG). Старые интенты не
сломаны. Классификация падений по `docs/VERIFY_PROMPT.md`: на этапе доводки
новых тестов падения были багами самих тестов (TraceService не делился
экземпляром между фейком банка и оркестратором → 0 записей в `trace_api_call`;
label документа-находки = номер документа, а не id; «честный отказ» требовал
запроса без локальных находок) — исправлены тесты, код продукта не менялся.

### ADR-12+ — детали реализации (2026-12-02)

**Границы нового слоя.** Данные архива лежат в `bank-api/fixtures/` (дословно из docx) и
`bank-api/generated/` (×10, seed `0xBA2C2026L`); схемы — в `contracts/bank-api/schemas/`.
`mockBank` читает fixtures при сидировании и хранит состояние в новых таблицах
`mb_clients/mb_client_accounts/mb_counterparties/mb_balances/mb_documents/...`.
`bankService` ходит к нему через `bank/api/HttpBankApiAdapter`; в тестах без HTTP —
`testsupport/InMemoryBankApiAdapter` поверх того же `BankApiDataset`.

**Судьба старых функций.** `transactions.search`, `payments.draft.*`, `forecast.get`
и старый `BankPort` остаются. Прогноз продолжает считаться по старым синтетическим
транзакциям (ADR-7): в архиве нет эндпоинта истории операций, а ломать работающий
гибридный прогноз нельзя. Новые интенты (`BALANCE`, `LIST_COUNTERPARTIES`,
`LIST_DOCUMENTS`, `DOCUMENT_STATUS`, `CREATE_DOCUMENT`) работают только через
`BankApiPort`. Старый `CREATE_PAYMENT` сохранён для регрессии; NLU направляет
«создай платёжный документ…» в `CREATE_DOCUMENT`.

**Подтверждение.** `onConfirmPayment` (интент «да/нет») смотрит на
`chat_session.pending_step`: `document.sign:<draftId>:<confirmationId>` → документный
путь, иначе — старый платёжный. Для документа: «да» → `grant` → `POST .../sign`;
«нет» → `deny`, локальный статус `CANCELLED`, банковский документ остаётся
Черновиком; молчание → TTL-джоба → `SILENT_TIMEOUT` + `CANCELLED`. `bank_document_id`
пишется только в GRANTED-строку (CHECK в БД).

**Ошибки нового API.** Формат архива: для баланса
`{timestamp,requestId,error:{code,message}}`, для остальных
`{timestamp,status,error,message,path}`. HTTP 400/404/409/422/500; 5xx ретраится
оркестратором один раз (как раньше), 4xx — сразу честный отказ. CONFLICT на повторный
sign исполненного документа; идемпотентность создания/подписания по
`X-Idempotency-Key`.

**Ограничения/допущения.** В архиве нет id статуса «Отклонен» — принят 17040;
`serviceType=MOBILE_CLIENT`; `currency` для балансов архива не указана — BYN (933);
у клиента 2000000022 счёт в `Клиенты список.docx` (`BY66…`) расходится с
`Балансы счетов.docx` (`BY02…`) — fixtures хранят оба документа дословно, а
генерённые данные строятся уже согласованно (Stage 4/5).

### Инварианты (нарушать нельзя)

1. **Платёж/подписание документа уходит только при `ConfirmationState == GRANTED`.**
   `DENIED`, `SILENT_TIMEOUT`, молчание, «нет» → отмена/отказ. Для нового API это
   `POST /api/v1/clients/{id}/documents/{documentId}/sign` (ADR-13): вызывается
   только из `onGranted`, `bank_document_id` пишется только в GRANTED-строку
   (CHECK в БД). Проверка в коде оркестратора, не в LLM.
2. **Модель не вызывает API и не создаёт платёж.** Модель только: классифицирует
   intent, извлекает слоты, перефразирует формулировки. Любой факт помечен
   источником (`FactSource`).
3. **Только синтетические данные** (фиксированный seed, генератор). Никаких реальных
   ФИО/УНП/счетов/транзакций.
4. **LLM видит полный текст запроса как есть (ADR-11).** Маскирование отменено
   (ненадёжно из-за произвольных форматов ввода). Защита — контур: локальная
   модель, `LlmClient` единственная точка вызова, публичные облачные LLM
   запрещены. Модель не вызывает API и не исполняет платежи.
5. **Незатронутые пробелы данных фиксируются, не додумываются** (`dataGaps`).

---

## 3. Архитектура

```
┌─────────────┐   ┌───────────────────────────────────────────────────┐
│ tsService   │   │                 bankService (Spring Boot)          │
│ (React)     │◄──┼──► ChatController / TelegramChatChannel           │
└─────────────┘   │        │            ← ADR-5: один интерфейс канала │
                  │        ▼                                          │
                  │  AgentOrchestrator   ← детерминированный автомат  │
                  │        │              диалога (код, не модель)    │
                  │        ▼                                          │
                  │  ┌─────────────┐    ┌──────────────────────┐      │
                  │  │ NLU/        │◄───┤ LLMClient (Ollama,   │      │
                  │  │ Extractor   │    │ локальная, ADR-1)    │      │
                  │  └─────────────┘    └──────────────────────┘      │
                  │        ▼                                          │
                  │  ┌───────────────────────────────────────┐        │
                  │  │ BankPort (interface)                  │        │
                  │  │   ├─ MockBankAdapter (профиль mock)   │        │
                  │  │   └─ RealBankAdapter (будущее)        │        │
                  │  └───────────────────────────────────────┘        │
                  │        ▼                                          │
                  │  TraceService → PostgreSQL                        │
                  │  (chat_session / chat_message / payment_draft /   │
                  │   payment_confirmation / trace_*)                 │
                  └───────────────────────────────────────────────────┘
```

Разделение ответственности:

| Блок | Тип | Ответственность |
|---|---|---|
| `AgentOrchestrator` | **код** | Конечный автомат сессии: intent → шаг → ожидание → подтверждение. Ретраи 500 (1 retry + backoff → вежливый отказ). |
| `NLU/Extractor` | **модель** | Свободный текст → `IntentRequest {intent, slots, confidence}`. Низкая confidence → `AMBIGUOUS`, код задаёт уточняющий вопрос. |
| `BankPort` / `MockBankAdapter` | код + fixtures | Операции: `transactions.search`, `payment.draft.create/confirm/cancel`, `forecast.get`. Возвращает DTO или `EMPTY`/`UPSTREAM_ERROR`. |
| `TraceService` | код | Пишет каждый шаг в аудит: вход, intent, вызовы мок-API, сырые JSON, факты, допущения, решение. |
| `Explainer` | код (сборка) + модель (формулировка) | Ответ «почему?» собирается из `trace_evidence` детерминированно; модель лишь перефразирует. |

---

## 4. Контракты: DTO, JSON-артефакты, enum'ы

### 4.1 Каталог контрактов (одна операция = request + все варианты ответа)

```
contracts/
  schemas/                      ← JSON Schema для валидации
  transactions/search/
    request.json
    response.ok.json
    response.empty.json          ← {"status":"EMPTY","items":[]}
    response.error.json          ← {"status":"UPSTREAM_ERROR","errorCode":500,...}
  payments/draft.create/
    request.json, response.ok.json, response.error.json
  payments/draft.confirm/
    request.json, response.ok.json, response.error.json, response.conflict.json
  payments/draft.cancel/
    request.json, response.ok.json, response.error.json
  forecast/get/
    request.json, response.ok.json, response.partial.json,
    response.empty.json, response.error.json
```

Правила:
- Каждый JSON — самодостаточный пример с синтетическими данными; он же fixture мока
  и он же тестовый fixture.
- Общий конверт ответа: `Envelope<T> { status: OK|EMPTY|UPSTREAM_ERROR|PARTIAL,
  payload?, error?, requestId, ts }`.
- *(Wave 1)* Нормализация EMPTY: пустой результат — это конверт
  `{"status":"EMPTY","payload":{"items":[]}}` (для forecast — payload с
  `dataGaps`), а не «голый» массив: конверт един для всех операций.
- *(Wave 1)* В `ErrorCode` добавлено значение `CONFLICT` (драфт уже
  подтверждён/отменён — `draft.confirm/response.conflict.json`, httpStatus 409).
- JSON Schema валидируется на входе адаптера и на выходе; расхождения при переходе
  на реальный API ловятся сразу.
- *(Wave 1)* Схемы лежат в `contracts/schemas/` (доменные: envelope, error,
  transaction, payment-draft, forecast; операционные: `schemas/ops/*-{request,
  response}.schema.json`). `$id` у схем НЕ используется — относительные `$ref`
  резолвятся от файла (networknt иначе уходит в сеть за `$id`).

### 4.2 Базовые DTO (Java records)

- `Envelope<T>` — конверт (см. выше).
- `TransactionDto { txnId, ts, amountMinor, currency, direction,
  counterpartyName, counterpartyUnp, category, accountId, status }`
- `SearchTransactionsRequest { accountId, dateFrom, dateTo, query?,
  counterpartyUnp?, category?, page, size }`
- `PaymentDraftDto { draftId, accountId, amountMinor, currency, recipientUnp,
  recipientName, purpose, status, createdAt, expiresAt, idempotencyKey }`
- `ConfirmPaymentRequest { draftId, confirmationId }` /
  `ConfirmPaymentResponse { paymentId, status: EXECUTED|REJECTED|PENDING }`
- `ForecastResponse { periods[], assumptions[], dataGaps[] }`, где
  `dataGap { field, reason, suggestion }`
- `ErrorDto { errorCode, httpStatus, message, retryable, traceId }`
- `IntentRequest { intent, slots, confidence, rawText }`

### 4.3 Enum'ы (все детерминированные, в коде)

| Enum | Значения |
|---|---|
| `SessionState` | `IDLE, AWAITING_INTENT, SEARCH_PRESENTED, AWAITING_PAYMENT_DETAILS, DRAFT_CREATED, AWAITING_CONFIRMATION, AWAITING_CLARIFICATION, EXECUTED, EXPIRED, CANCELLED` |
| `Intent` | `SEARCH_TXNS, CREATE_PAYMENT, CONFIRM_PAYMENT, CANCEL_PAYMENT, FORECAST, EXPLAIN, SMALL_TALK, OUT_OF_SCOPE, AMBIGUOUS` |
| `DraftStatus` | `DRAFT, AWAITING_CONFIRMATION, CONFIRMED, EXECUTING, EXECUTED, REJECTED_BY_USER, CANCELLED, EXPIRED` |
| `StepStatus` | `PENDING, RUNNING, DONE, EMPTY, FAILED_RETRYABLE, FAILED_FATAL, SKIPPED_NEEDS_INPUT` |
| `ErrorCode` | `UPSTREAM_500, TIMEOUT, EMPTY_RESULT, VALIDATION, AMBIGUOUS_QUERY, MISSING_CONFIRMATION, LIMIT_EXCEEDED` |
| `ConfirmationState` | `NOT_REQUESTED, REQUESTED, GRANTED, DENIED, SILENT_TIMEOUT` |
| `FactSource` | `API_FACT, USER_INPUT, ASSUMPTION, LLM_INFERENCE` — на каждое поле ответа/трейса |

---

## 5. Схемы БД (Flyway, PostgreSQL)

### 5.1 Сессии и чат

```sql
chat_session (
  id UUID PK,
  channel TEXT CHECK (channel IN ('web','telegram')),
  external_chat_id TEXT,
  state session_state,                 -- enum SessionState
  last_intent TEXT,
  pending_question TEXT,               -- что спросили последним
  pending_step TEXT,                   -- какой шаг ждём
  created_at TIMESTAMPTZ, updated_at TIMESTAMPTZ,
  UNIQUE (channel, external_chat_id)
);

chat_message (
  id BIGSERIAL PK,
  session_id UUID FK → chat_session,
  role TEXT CHECK (role IN ('user','agent','system','tool')),
  content TEXT,
  structured JSONB,                    -- нормализованный payload (intent, slots, кнопки)
  step_id BIGINT FK → trace_step,
  created_at TIMESTAMPTZ
);
CREATE INDEX idx_msg_session_ts ON chat_message (session_id, created_at);
```

### 5.2 Черновик платежа и подтверждение

```sql
payment_draft (
  id UUID PK,
  session_id UUID FK,
  status draft_status,
  account_id TEXT, amount_minor BIGINT, currency CHAR(3),
  recipient_unp TEXT, recipient_name TEXT, purpose TEXT,
  idempotency_key UUID UNIQUE,         -- генерируется при создании драфта
  created_at, updated_at, expires_at
);

payment_confirmation (
  id UUID PK,
  draft_id UUID FK,
  state confirmation_state,
  requested_at TIMESTAMPTZ, resolved_at TIMESTAMPTZ,
  resolved_by TEXT,                    -- 'user:yes' | 'user:no' | 'silent_timeout'
  user_message_id BIGINT FK → chat_message,   -- доказательство явного «да»
  UNIQUE (draft_id, id)
);
-- + partial index: на драфт максимум одна GRANTED
CREATE UNIQUE INDEX ux_conf_granted ON payment_confirmation (draft_id)
  WHERE state = 'GRANTED';
```

`payment_id` банка пишется только в строку с `state='GRANTED'`.
ADR-6: `@Scheduled` джоба переводит `REQUESTED` старше TTL (5 мин, настраиваемый) в
`SILENT_TIMEOUT` и закрывает ожидание.

### 5.3 Трейс / аудит

```sql
trace_step (                          -- один шаг сценария
  id BIGSERIAL PK,
  session_id UUID FK,
  seq INT,
  intent TEXT, step_type TEXT, status step_status,
  started_at TIMESTAMPTZ, finished_at TIMESTAMPTZ, latency_ms INT
);

trace_api_call (                      -- каждый вызов BankPort
  id BIGSERIAL PK,
  step_id BIGINT FK,
  operation TEXT,                      -- 'transactions.search' и т.д.
  request_body JSONB,                  -- сырой запрос к мок-API
  response_body JSONB,                 -- сырой ответ (OK/EMPTY/ERROR)
  envelope_status TEXT, error_code TEXT,
  is_mock BOOLEAN DEFAULT true,        -- станет false при реальном API
  created_at TIMESTAMPTZ
);

trace_evidence (                      -- факты vs допущения
  id BIGSERIAL PK,
  step_id BIGINT FK,
  field TEXT,                          -- 'recipient_unp', 'amount' ...
  value TEXT,
  source fact_source,                  -- API_FACT/USER_INPUT/ASSUMPTION/LLM_INFERENCE
  origin TEXT,                         -- trace_api_call.id / message_id / 'rule:default'
  created_at TIMESTAMPTZ
);
```

`trace_evidence` — ядро объяснимости: ответ «почему?» = чтение таблицы за шаг,
без обращения к модели за фактами.

---

## 6. Мок-слой

- **Отдельный HTTP-сервис `mockBank`** (Spring Boot, порт 8100, БД `mockbank`,
  Flyway `V1__mock_bank.sql`); bankService ходит к нему через
  `bank/http/HttpClientBankAdapter implements BankPort` (профиль `mock`).
  Детали — `docs/MOCK_BANK_PLAN.md`.
- **REST по контрактам** `contracts/ops/*` (5 операций), валидация JSON Schema на
  входе/выходе, конверт `Envelope<T>`, ошибки дословно из fixtures.
- **Персистентность**: `mb_transactions` (500 синтетических, fixed seed 0x5EED42,
  сидирование идемпотентно), `mb_drafts`, `mb_payments` (UNIQUE `idempotency_key`).
  Драфты/платежи **переживают рестарт**.
- **Идемпотентность банка**: confirm по заголовку `Idempotency-Key` → тот же
  `paymentId` без второго исполнения; CONFLICT на отменённый/погасший драфт.
- **Режимы сбоев для демо** (админ-API мок-банка `:8100`, без рестарта):
  - `mockbank.mode = happy | empty | error500 | flaky` — глобально и/или per-operation;
  - `flaky`: N-й вызов → 500, следующий → OK (демо ретрая);
  - `POST /admin/latency {"minMs":..,"maxMs":..}` — симуляция медленного банка;
  - `POST /admin/reset` — сброс состояния между прогонами.
- `MockBankAdapter` (in-memory) остаётся **только как fake для тестов** (не Spring-бин).
- Генератор синтетики: счёт, ~500 транзакций, контрагенты — **фиксированный seed**
  (воспроизводимое демо).
- Политика ретраев — в оркестраторе (код): 1 retry с backoff, затем вежливый отказ
  и `FAILED_RETRYABLE → FAILED_FATAL` в трейсе.

---

## 7. Волны / Milestones (обновляй статусы!)

### Wave 0 — Каркас `[x]`
- [x] Репо, docker-compose (postgres + bankservice + frontend)
- [x] Telegram-канал через интерфейс (`ChatChannel`, `MessageListener`, `ChatBotRunner`)
- [x] Web `ChatController` (echo)
- [x] Профили Spring: `mock` / `real`, конфиг TTL, `mock.mode`
- [x] Скелет пакетов: `api/`, `agent/`, `bank/`, `trace/`
- [x] ~~CI-линт на маскирование банковских полей в промптах~~ *(отменён ADR-11 — линт удалён в Stage 0 `CACHE_PLAN.md`)*
- [x] Сменить `DDL_AUTO` в docker-compose на `validate`, добавить flyway

Что сделано (для контекста следующей сессии):
- Профиль выбирается `SPRING_PROFILES_ACTIVE` (по умолчанию `mock`); `mock.mode`
  и `payment.confirmation.ttl` (ISO-8601, дефолт PT5M) — в `application.properties`,
  демо-переопределение TTL 60s — в `application-demo.properties`.
  Классы: `bank/MockProperties`, `agent/ConfirmationProperties` (подхватываются
  через уже включённый `@ConfigurationPropertiesScan`).
- Скелет пакетов — `package-info.java` с описанием ответственности каждого пакета.
- Линт: `scripts/lint-prompt-masking.sh` (логика в ADR-9), запускается в новом
  `.github/workflows/ci.yml` вместе с `./gradlew build -x test` (контекст Spring
  в тестах требует БД — тесты в CI появятся в Wave 1–2).
  *(УДАЛЁН в Wave 5 Stage 0 — ADR-11: линт и маскирование отменены.)*
- Flyway: зависимости `spring-boot-flyway` + `flyway-core` +
  `flyway-database-postgresql` в `build.gradle.kts`, конфиг в `application.properties`,
  пустая директория `src/main/resources/db/migration` (реальные миграции — Wave 1).
  `DDL_AUTO` по умолчанию теперь `validate` и в `application.properties`, и в compose.
- Gradle wrapper откачен на 9.8.2 (дистрибутив 9.9.2 не скачивается из-за таймаутов
  сети; 9.8.2 уже была в кэше и проект собирался с ней — проверено сборкой).

### Wave 1 — Контракты и БД `[x]`
- [x] Все JSON fixtures (request / response.ok / empty / error / conflict / partial) + JSON Schema
- [x] DTO-records + мапперы + валидация по схеме
- [x] Flyway-миграции V1: `chat_session`, `chat_message`, `payment_draft`,
      `payment_confirmation` (+ partial index), `trace_step`, `trace_api_call`, `trace_evidence`
- [x] Тест: каждый fixture валиден по схеме; миграция поднимается на чистой БД

Что сделано (для контекста следующей сессии):
- `contracts/schemas/` — 5 доменных схем + 10 операционных (`ops/*`);
  `contracts/{transactions,payments,forecast}/...` — 19 fixtures с согласованной
  синтетикой (счёт `BY75SYNT...`, УНП `191xxxxxx`, суммы в минорных единицах).
- DTO (пакет `bank/`): `Envelope<T>`, `ErrorDto`, `TransactionDto`,
  `SearchTransactionsRequest`, `PaymentDraftDto`, `ConfirmPaymentRequest/Response`,
  `ForecastResponse` (+ `Period`, `DataGap`); enum'ы: `ErrorCode` (+CONFLICT),
  `DraftStatus`. Пакет `agent/`: `SessionState`, `Intent`, `ConfirmationState`,
  `IntentRequest`. Пакет `trace/`: `StepStatus`, `FactSource`.
- `ContractValidator` (bank/) — валидация по JSON Schema (networknt 1.5.8;
  внутри валидатора Jackson 2, DTO — Jackson 3, стык через строку).
  Нюанс: у схем не должно быть `$id` (иначе networknt уходит в сеть).
- `V1__init.sql` — вся схема §5: PG enum'ы, CHECK-констрейнты, partial unique
  index `ux_conf_granted` (инвариант 2), `idx_msg_session_ts`.
- Тесты: `ContractFixturesTest` (22 кейса: все fixtures по схемам + негативный
  + DTO-в-envelope) — зелёные локально. `FlywayMigrationTest` (Testcontainers,
  гоняет настоящий Flyway, проверяет таблицы и запрет второй GRANTED) —
  `disabledWithoutDocker=true`: локально без Docker скипается, в CI выполняется.
- `contextLoads` теперь `@EnabledIfEnvironmentVariable(SPRING_DATASOURCE_URL)` —
  без живой БД локальный `./gradlew test` зелёный.
- Зависимости: `spring-boot-flyway`, `flyway-core`, `flyway-database-postgresql`,
  `json-schema-validator`, `testcontainers-bom + junit-jupiter + postgresql`.

### Wave 2 — Мок и детерминированная логика `[x]`
- [x] `MockBankAdapter` + режимы `happy/empty/error500/flaky` (+ per-operation через `mock.operations.*`)
- [x] Генератор синтетики (fixed seed)
- [x] `AgentOrchestrator`: автомат сессии; intent'ы в тестах подаются hard-coded (модель ещё не нужна)
- [x] Подтверждение: `yes/no/silence`, идемпотентность, TTL-джоба (5 мин, demo-короче)
- [x] Тесты: полный цикл «поиск → драфт → да → исполнено»; «нет → ничего не ушло»;
      «молчание → отменено»; «500 → retry → отказ»; «empty → честный пустой ответ»;
      идемпотентность «двойной confirm → один платёж»

Что сделано (для контекста следующей сессии):
- `bank/BankPort` — интерфейс с операциями `transactions.search`, `payments.draft-create`,
  `payments.draft-confirm`, `payments.draft-cancel`, `forecast.get` (константы OP_* —
  ключи `trace_api_call.operation`). Ответы — `Envelope<T>`; ошибки не бросаются,
  а выражены статусами конверта (политику ретраев держит оркестратор).
- Новые DTO: `SearchTransactionsResponse`, `CreateDraftRequest`, `CancelDraftRequest`,
  `CancelDraftResponse`, `ForecastRequest`. `Envelope` и `SearchTransactionsRequest`
  помечены `@JsonInclude(NON_NULL)` — схемы с `additionalProperties:false` не пропускают null.
- `MockBankAdapter` (профиль `mock`): валидация запроса и ответа по JSON Schema на каждом
  вызове (`ContractValidator`), fixtures ошибок читаются из `contracts/**/response.error.json`
  и `response.conflict.json` (сообщения — дословно из контрактов), поиск — по синтетике
  генератора, forecast — из fixture response.ok.json. Режимы: глобальный `mock.mode`
  и per-operation `mock.operations.search|draft-create|draft-confirm|draft-cancel|forecast`
  (per-operation приоритетнее; EMPTY осмыслен только для поиска). FLAKY: первые N вызовов
  операции → 500, следующий → OK (N = `mock.flaky-failures`, счётчики на операцию).
  Мок логирует себя в `trace_api_call` с `is_mock=true` через `TraceSink`.
  Идемпотентность уровня банка: повторный confirm того же idempotency_key → тот же
  paymentId без второго исполнения; confirm отменённого драфта → CONFLICT (fixture).
- `bank/Contracts` — бин с корнем `contracts/` (`mock.contracts-path` или авто-поиск
  contracts, ../contracts, ../../contracts); `bank/BankConfig` — его проводка.
- `bank/SyntheticDataGenerator` — seed 0x5EED42: счёт `BY75SYNT00000000000000000001`,
  500 транзакций за 2026-06-01..2026-10-28, 7 фиксированных контрагентов (УНП 191xxxxxx..197xxxxxx),
  поиск с фильтрами дат/подстроки/УНП/категории и пагинацией. Данные детерминированы.
- `trace/TraceSink` + `trace/TraceService` (@Service, JdbcTemplate — не JPA: PG enum'ы/JSONB
  у схем, Hibernate только валидирует, ADR-4). Контекст шага — ThreadLocal-скоуп
  `openStep(stepId)`: адаптер логирует вызовы внутри шага оркестратора;
  `lastApiCallId()` — origin для `trace_evidence` (`api_call:<operation>:<id>`).
- `agent/AgentOrchestrator` — детерминированный автомат: SEARCH_TXNS / CREATE_PAYMENT /
  CONFIRM_PAYMENT (да|нет) / CANCEL_PAYMENT / FORECAST / AMBIGUOUS / EXPLAIN / SMALL_TALK /
  OUT_OF_SCOPE. Инвариант 1 проверяется кодом: исполнение только после GRANTED;
  «нет» → DENIED → cancel; позднее «да» после SILENT_TIMEOUT/DENIED → отказ.
  Ретраи: 1 retry с backoff (`agent.retry.backoff`), в трейсе шаг-1 → FAILED_RETRYABLE,
  шаг-retry → FAILED_FATAL. Все ответы/факты пишутся в trace_* с FactSource
  (факты API = API_FACT, дефолт accountId = ASSUMPTION `rule:default`, детали платежа = USER_INPUT).
- `agent/SessionRepository`, `agent/PaymentRepository` (JdbcTemplate). Подтверждение:
  `grant/deny` c user_message_id (доказательство явного «да» — id chat_message).
  `recordPaymentResult` пишет payment_id только в GRANTED-строку.
- V2-миграция: колонка `payment_confirmation.payment_id` + CHECK
  `state = 'GRANTED' OR payment_id IS NULL` — инвариант 1 теперь гарантирован и самой БД.
- `agent/ConfirmationSweepJob` (@Scheduled, `payment.confirmation.sweep-interval`, дефолт 10 c):
  REQUESTED старше TTL (`payment.confirmation.ttl`, 5 мин; 60 c в demo) → SILENT_TIMEOUT,
  драфт → CANCELLED, сессия → CANCELLED. @EnableScheduling в `agent/SchedulingConfig`.
- Тесты: 44 зелёные / 2 скипа. Ключевое решение — **embedded PostgreSQL 16 (zonky
  `io.zonky.test:embedded-postgres`, бинарники darwin-amd64/linux-amd64 16.16.0 в
  testRuntimeOnly)**: DB-тесты Wave 2 идут без Docker и в CI. `PaymentFlowDbTest` —
  все 6 критериев готовности на настоящей схеме (Flyway V1+V2), intent'ы hard-coded;
  `SpringWiringDbTest` — реальный Spring-контекст (профиль mock) на embedded PG;
  `MockBankAdapterTest` (11 кейсов, фейк TraceSink без БД) + `SyntheticDataGeneratorTest`.
  Скипы без изменений: `BankServiceApplicationTests`, `FlywayMigrationTest` (Testcontainers,
  нужен Docker). CI-шаг `./gradlew build -x test` заменён на `./gradlew test`.
- Нюанс JdbcTemplate: параметры java.time.Instant → PG требует `Timestamp.from(...)`.

### Wave 3 — Модель и объяснимость `[x]`
- [x] Ollama/vLLM в docker-compose, `LLMClient` — единственная точка вызова, маскирование слотов
- [x] `NLU/Extractor`: intent + слоты + confidence; `AMBIGUOUS` → уточняющий вопрос (код)
- [x] `Explainer` из `trace_evidence`
- [x] Прогноз-гибрид: код считает цифры + `dataGaps`, модель оформляет текст
- [x] E2E через Telegram на мок-данных (код подключён: `AgentMessageHandler` вместо эхо,
      веб — через `WebChatChannel`, ADR-5; живой прогон сценария выполняется пользователем
      по `docs/DEMO.md` — код, тесты и скрипты готовы к защите)

Что сделано (для контекста следующей сессии):
- **Модель (ADR-10):** сервис `ollama` в docker-compose (внутренняя сеть `backend`,
  порт 11434 наружу НЕ публикуется — только вручную для отладки), volume `ollama`.
  bankservice получает `LLM_BASE_URL=http://ollama:11434`, `LLM_MODEL=qwen2.5:7b-instruct`.
  Перед первым запуском: `docker compose exec ollama ollama pull qwen2.5:7b-instruct`.
- `agent/llm/`: `LlmClient` (интерфейс, единственная точка вызова), `OllamaLlmClient`
  (/api/chat, stream=false, temperature 0.1, таймаут `llm.timeout`, для NLU —
  constrained JSON через `format:"json"` — закрыт вопрос §8 о слотах),
  `LlmUnavailableException`, `PromptTemplates` (resources/prompts/*.md —
  nlu-system / explain-system / forecast-system). Любая ошибка/таймаут/невалидный
  JSON → исключение → вызывающий код честно сообщает о недоступности, не выдумывает.
- ~~`agent/nlu/PromptMasker` (инвариант 4)~~ **УДАЛЁН в Wave 5 Stage 0 (ADR-11):**
  маскирование IBAN/УНП/сумм/имён отменено как ненадёжное (произвольные форматы ввода);
  в LLM уходит полный текст запроса как есть, защита — периметром (локальная модель,
  `LlmClient` единственная точка вызова). Условие возврата масок — только облачная LLM.
- `agent/nlu/NluExtractor`: текст → `IntentRequest`; невалидный intent/confidence
  < `agent.nlu.min-confidence` (0.6) → AMBIGUOUS; недоступность модели →
  AMBIGUOUS + слот-флаг `system.llmUnavailable`, по которому оркестратор честно
  сообщает о сбое (не «уточняющий вопрос»). *(После ADR-11 модель видит сырой текст.)*
- `agent/AgentOrchestrator`: новый вход `handleText(channel, chatId, text)` — NLU-шаг
  пишется в trace (`nlu.classify`: rawText USER_INPUT, modelOutput/intent/slots/confidence
  LLM_INFERENCE; после Stage 0 — без maskedText). Старый `handle(...)` сохранён —
  тесты Wave 2 (hard-coded IntentRequest) работают без изменений (старый конструктор
  оставлен совместимым, полный — `@Autowired`).
- `agent/Explainer`: «почему?» собирается кодом из `trace_evidence` + `trace_step`
  (чтение — новые `TraceService.stepsBySession/evidenceBySession`), помечается
  API_FACT/USER_INPUT/ASSUMPTION/LLM_INFERENCE и origin (в т.ч. rule:*); модель
  перефразирует собранный кодом текст (после ADR-11 — сырой); без модели/при сбое —
  детерминированный текст без потерь.
- `agent/forecast/ForecastCalculator` (ADR-7): цифры считает код — постраничный
  `transactions.search` за окно (8 недель), агрегаты приход/расход/нетто по неделям,
  тренд (сравнение половин окна), `dataGaps` (пустые недели + `openingBalance`),
  конверт OK/PARTIAL/EMPTY. Модель получает только агрегаты и пишет качественный
  комментарий (`forecast.phrase`, LLM_INFERENCE); числа в ответе — только из кода.
  Вызовы `forecast.get` мока оркестратором больше не используются (мок не тронут).
- `chat/handler/AgentMessageHandler` заменил `EchoMessageHandler` — Telegram теперь
  идёт в оркестратор (E2E-канал); `/start` — приветствие.
- Парсинг сумм из свободного текста: `parseLongOrNull` берёт только цифры
  («120,50 руб» → 12050 минорных).
- Тесты (НЕ запускались в этой сессии — по границе задачи): `NluFallbackTest`
  (AMBIGUOUS-fallback, недоступность; маски-слоты убраны в Stage 0),
  `ExplainabilityDbTest` (объяснимость из трейса, embedded PG),
  `ForecastHybridDbTest` (агрегаты = генератор, PARTIAL/dataGaps).
  `PromptMaskingTest` удалён в Stage 0 (ADR-11).
- Не тронуто (на момент Wave 3): Wave 4, мок-адаптер, кэш NLU (Wave 5), профиль real.
  *(Wave 4 и Wave 5 Stage 0–1 выполнены ниже; мок-адаптер и профиль real не менялись.)*

### Wave 4 — Демо и самопроверка `[x]`
- [x] Сценарии демо с переключением режимов сбоев (`scripts/demo.sh`, env/конфиг)
- [x] Прогон чек-листа §9 (статически, по коду и конфигам)
- [x] README/скрипт демо (`README.md`, `docs/DEMO.md`)

Что сделано (для контекста следующей сессии):
- `scripts/demo.sh` — `up [profile]`, `warm`, `mode <happy|empty|error500|flaky> [op]`,
  `logs`, `status`, `down`. Переключение режима = `MOCK_MODE` (глобально) или
  `SPRING_APPLICATION_JSON={"mock.operations.<op>":"<mode>"}` (per-operation),
  перезапуск только bankservice. `docker-compose.yml` прокидывает `MOCK_MODE`,
  `MOCK_FLAKY_FAILURES`, `SPRING_APPLICATION_JSON`, `NLU_CACHE_*`.
- `README.md` (корень) — как поднять, прогреть Ollama, команды, что показать жюри.
- `docs/DEMO.md` — пошаговый Telegram-сценарий (поиск → платёж → «да»/«нет»/молчание →
  прогноз → «почему?» → 500 → пустой поиск) с командами переключения режима.
- Чек-лист §9 (статический прогон по коду/конфигам):

| # | Критерий | Статус | Доказательство (код/конфиг) |
|---|---|---|---|
| 1 | Цепочка шагов | ✅ | `AgentOrchestrator` (SEARCH/CREATE/FORECAST + `SessionState`); `PaymentFlowDbTest.fullCycle`, `ForecastHybridDbTest` |
| 2 | Платёж только после «да» | ✅ | `onGranted` (инвариант 1), V2 CHECK + `ux_conf_granted`; `PaymentFlowDbTest` «нет»/«молчание»/«да» |
| 3 | Ошибка 500 | ✅ | `MockBankAdapter.shouldFail` ERROR500 + 1 retry в `callWithRetry`; `MockBankAdapterTest`, `PaymentFlowDbTest` |
| 4 | Пустой поиск | ✅ | `mock.mode=empty` → `Envelope.EMPTY`; `PaymentFlowDbTest.emptyMode`, `MockBankAdapterTest` |
| 5 | Неоднозначность | ✅ | `NluExtractor` confidence<0.6 → AMBIGUOUS; `onAmbiguous` → `AWAITING_CLARIFICATION`; `NluFallbackTest` |
| 6 | Логирование | ✅ | `TraceService` (trace_step/api_call/evidence, сырые JSON); `MockBankAdapter` логирует каждый вызов |
| 7 | Объяснимость | ✅ | `Explainer` из `trace_evidence`; `ExplainabilityDbTest` |
| 8 | Пробелы без додумывания | ✅ | `ForecastCalculator.dataGaps` + `ASSUMPTION` в трейсе; `ForecastHybridDbTest` |
| 9 | Только синтетика | ✅ | `SyntheticDataGenerator` seed 0x5EED42 + contracts fixtures; CI-линт масок удалён (ADR-11), синтетика гарантирована генератором |
| 10 | Данные не в публичную LLM | ✅ | единственный `LlmClient`→`OllamaLlmClient`; `docker-compose` ollama без внешних портов; ADR-11 (текст как есть) |
| 11 | Готовность к реальному API | ✅ | `BankPort` + `bank/http/HttpClientBankAdapter` (профиль `mock`) + отдельный сервис `mockBank/`; реальный API = тот же клиент с другим `base-url` |

Примечание: живой E2E-прогон через Telegram (пункт 1) выполняется пользователем по
`docs/DEMO.md` — код и тесты готовы.

### Wave 5 — Кэширование NLU `[x]` — **Stage 0–4 готовы; см. `docs/CACHE_PLAN.md`**
Подробный план, схема, инварианты и стадии 0–4 — в отдельном файле `docs/CACHE_PLAN.md`.
Stage 0 (отмена маскирования, ADR-11), Stage 1 (точный кэш), Stage 2 (fuzzy + валидация
слотов), Stage 3 (LLM-валидатор) и Stage 4 (прогрев + метрики) — выполнены.

Что сделано (для контекста следующей сессии):
- **Stage 2 (fuzzy + валидация слотов):** `NluCache.findCandidates` — trigram top-k
  (pg_trgm, порог `nlu.cache.similarity-threshold`, сначала кэш пользователя, затем
  глобальный безслотовый); `NluCache.validateSlots` — детерминированная сверка
  слотов-сущностей кандидата с `user_entities` И с текстом запроса (смена контрагента
  → детерминированный miss); `registerEntities` пишет контрагента/счёт в `user_entities`
  при записи в кэш пользователя.
- **Stage 3 (LLM-валидатор):** `NluValidator` — короткий промпт
  (`prompts/cache-validator-system.md`) с k кандидатами → `REUSE(k)|DIFFERENT|UNSURE`;
  REUSE выдаёт кэшированный IntentRequest, иначе полный разбор. Недоступность модели →
  `UNSURE` (безопасный fallback). Промпт — только сравнение смысла, без исполнительной
  логики (инвариант 2). Конфиг `nlu.cache.validator-enabled`.
- **Stage 4 (прогрев + метрики):** `CacheMetrics` (in-memory счётчики `cache_hit_rate`,
  `llm_calls_saved`, инкремент кодом, привязка к шагу `trace_step.step_type='nlu.cache'`,
  `GET /api/admin/cache/metrics` + снапшот в лог); `scripts/warmup-cache.sh` (+ команда
  `demo.sh warmup`) прогревает глобальный кэш (фразы без слотов) и кэш демо-пользователя
  (фразы со слотами) + `user_entities`; `demo.sh metrics` — снапшот.
- **Идемпотентность кэша:** `storeGlobal`/`storeUser` используют `ON CONFLICT ... DO UPDATE`
  (UNIQUE `(compact)` / `(user_key, compact)`) — повторный полный разбор того же текста
  обновляет запись, дублей нет (`NluCacheStage2DbTest.repeatedFullParseUpdatesInsteadOfDuplicating`).
- **Тесты (написаны и ПРОГНАНЫ — зелёные):** `NluCacheStage1DbTest` (4), `NluCacheStage2DbTest`
  (5: перефраз→hit без LLM, смена контрагента→miss, неизвестный контрагент→miss, идемпотентность),
  `NluCacheStage3DbTest` (5: REUSE по перефразе, UNSURE→полный разбор, недоступность валидатора→fallback,
  промпт без исполнения, REUSE с плохим индексом→UNSURE). Полный прогон: 70 тестов, 0 падений, 1 скип.

### Wave 7 — DATASET-таски (API архива + данные ×10) `[x]` — **см. `docs/DATASET_CHECKLIST.md`, `docs/DATASET_REPORT.md`**

- [x] Fixtures docx дословно (`bank-api/fixtures/`), 15 JSON Schema
      (`contracts/bank-api/schemas/`), генератор ×10 (seed `0xBA2C2026L`,
      `bank-api/generated/`), эндпоинты архива в `mockBank`, `BankApiPort` +
      оркестратор-интенты (`bank/api/`), ADR-12…ADR-16 — все Этапы 1–5 закрыты
      (см. пометки в чек-листе).
- [x] Итоговый прогон 2026-12-02 (`./gradlew test --rerun-tasks`): shared 1048,
      mockBank 32, bankService 124 — **1204 теста, 0 падений, 1 скип**
      (`BankServiceApplicationTests` — без Docker). Данные: 80 клиентов,
      150 контрагентов, 102 баланса, 300 документов (статусы 17000/17020/17040/17041).
- [x] **Smoke выполнен** (Docker Desktop есть — первичная оценка «Docker нет» была
      ошибкой окружения): веб-канал /api/chat на 3 случайных клиентах, полный
      цикл «создай…» → «да» → Исполнен. По пути найдены и закрыты 4 дефекта
      (мост веб→оркестратор, documents-array схема, NLU-даты, «да/нет» bypass) —
      подробности в `DATASET_REPORT.md` §8 и пометке пункта F чек-листа.

### Wave 6 — Отдельный мок-банк (HTTP-сервис) `[x]` — **готовы; см. `docs/MOCK_BANK_PLAN.md`**
- `:shared` (общий DTO/Envelope/ContractValidator/SyntheticDataGenerator/Contracts),
  `:mockBank` (standalone Spring Boot, порт 8100, Flyway, БД `mockbank`).
- 5 REST-эндпоинтов по контрактам `contracts/ops/*`, валидация по схеме, конверт `Envelope`.
- Персистентность: `mb_transactions` (500, seed 0x5EED42), `mb_drafts`, `mb_payments`
  (UNIQUE `idempotency_key`); драфты/платежи переживают рестарт.
- Идемпотентность confirm по `Idempotency-Key`; CONFLICT на отменённый драфт.
- Режимы happy/empty/error500/flaky + latency + админ-API `/admin/mode|latency|reset`.
- bankService: `HttpClientBankAdapter` (профиль `mock`), `MockBankAdapter` — in-memory fake.
- Тесты: `MockBankApiTest` (8), `MockBankPersistenceTest` (3), `HttpClientBankAdapterTest` (4);
  существующие 70 тестов bankService зелёные. Полный прогон: bankService 75, mockBank 11, 0 падений.

### Wave 8 — Нечёткий поиск (ADR-17) `[x]` — **см. `docs/FUZZY_SEARCH_CHECKLIST.md`**
- [x] Этапы 1–4 закрыты: ADR-17 + контракты поиска; ILIKE-слой (мок-банк +
      локальные черновики + мерж); NLU-слоты `searchQuery`/`searchVariants`,
      оркестратор `FIND_ANYTHING`, мост клавиатуры, выбор из кнопок, TTL;
      E2E + инвариантные тесты (`FindAnythingDbTest`, `FindAnythingE2eTest`,
      `ModelBoundaryTest`, `MockBankUniversalSearchTest`,
      `UniversalSearchServiceDbTest`).
- [x] Итоговый прогон 2026-12-02 (`./gradlew test`): 1257 тестов, 0 падений,
      1 скип (`BankServiceApplicationTests` — среда без живой БД/Docker).

### Wave 9 — Расширения демо-сценариев `[x]` (2026-12-02)
- [x] «Показать избранные/за период/по сумме» — слоты `isFavorite`,
      `dateFrom/dateTo` уже работали; добавлены `amountLimit`+`amountCompare`
      (агрегация кодом по `COMMON_COLUMNS_AMOUNT` из атрибутов; цифры не
      у модели — ADR-7) + примеры в промпт (`nlu-system.md`, model-version
      `+nlu5`).
- [x] «Повтори/скопируй документ № X» — синонимы в промпт `CREATE_DOCUMENT`
      (механика docNumber уже была).
- [x] Сценарий «оплати последний документ X» одной фразой: `LIST_DOCUMENTS`
      при самом свежем черновике (17000) предлагает «подписать?» и ставит
      `pending_step pay.draft:<docId>:<clientId>`; «да» (`CONFIRM_PAYMENT`)
      маршрутизируется в `CREATE_DOCUMENT` с реквизитами черновика из банка
      (контрагент/УНП/сумма/дата — только справочник, ADR-14) и ВТОРЫМ явным
      подтверждением подписи (инвариант 1 не тронут); «нет» — честный отказ.
- [x] Тесты: `DocumentFlowDbTest` +3 (избранные, фильтр по сумме, полный
      pay.draft-цикл «да»/«нет»). Регрессия: 1274 теста, 0 падений, 1 скип.

---

## 8. Открытые вопросы (решить по ходу)

- [x] Какая именно локальная модель (Qwen/Llama/Mistral? размер, RAM демо-машины)?
      — **Решено в Wave 3 (ADR-10):** Ollama + `qwen2.5:7b-instruct` (компактная
      мультиязычная, русский хороший, ~5-6 GB RAM в Q4_K_M). Смена — только `LLM_MODEL`.
- [x] Слоты платежа: NER моделью или JSON-schema-constrained выводом?
      — **Решено в Wave 3:** constrained JSON — Ollama `format:"json"` + жёсткий
      промпт со списком слотов; реальные значения в слоты подставляет код.
      *(Часть про маски отменена ADR-11 — модель возвращает значения из сырого текста.)*
- [x] Нужен ли админ-заголовок/эндпоинт для переключения `mock.mode` на живом демо?
      — **Решено в Wave 4, доработано в Wave 5:** базовый путь — env/конфиг
      (`scripts/demo.sh mode <mode> [op]`). Дополнительно добавлен минимальный админ-эндпоинт
      **без рестарта** (только профиль `mock`, только демо): `POST /api/admin/mock/mode`
      `{"mode":"error500"}` или `{"mode":"happy","operation":"draft-confirm"}` меняет общий
      бин `MockProperties` в рантайме (`bank/MockAdminController`); `demo.sh mode` теперь
      сначала пробует его, при недоступности — fallback на рестарт. В профиле `real` бин
      не создаётся, эндпоинт недоступен.
- [x] TTL в demo-профиле: 60 сек? — **Решено: да, 60 сек.** Зафиксировано в
      `application-demo.properties` (`payment.confirmation.ttl=PT60S`), см. ADR-6.
- [x] Где хранить `payment_id` «банка»? — **Решено в Wave 2:** колонка
      `payment_confirmation.payment_id` (миграция V2) с CHECK
      `state = 'GRANTED' OR payment_id IS NULL` — инвариант 1 гарантирован на уровне БД.
- [x] Идемпотентность confirm: где закрывается? — **Решено в Wave 2, два уровня:**
      оркестратор не вызывает порт повторно, если драфт EXECUTED (возвращает записанный
      paymentId); мок-«банк» дополнительно дедуплицирует по idempotency_key (тот же ответ
      без второго исполнения). CONFLICT — только для отменённых/погасших драфтов (fixture).
- [x] Тестам Wave 2 нужна была БД без Docker — **Решено:** embedded PostgreSQL 16
      (zonky) в тестовой конфигурации; в CI тоже работает (linux-бинарники).
- [x] Web-канал: оставить echo до Wave 3 или сразу перенаправить в оркестратор?
      — **Решено в Wave 5:** веб подключён к оркестратору через тот же интерфейс
      `ChatChannel` (ADR-5) — `chat/web/WebChatChannel` (новая реализация `ChatChannel`)
      принимает сообщения от `ChatController` (`POST /api/chat/messages`) и прогоняет их
      через общий `MessageListener` (AgentMessageHandler → AgentOrchestrator). Ответы
      кладутся в транскрипт чата (`GET /api/chat/messages?chatId=...`). Это НЕ эхо:
      веб и Telegram идут одним путём, различаясь только `channel`-ключом сессии
      (`ChatChannel.name()`); `AgentMessageHandler` берёт имя канала из отправителя.
- [x] Нечёткий поиск (Wave 8): что отвечает агент при сбое банка, если локальные
      черновики найдены? — **Решено в ADR-17 (Этап 2/4):** ошибка банка не глушит
      локальные находки — пользователь получает найденные черновики; честный
      отказ «банк не ответил» — только если локальных находок нет. Зафиксировано
      тестом `FindAnythingE2eTest.mock500BothAttemptsRetryThenHonestRefusal`.
- [x] «Покажи документ альфа» возвращает ВСЕ документы, включая Гамму/Бету —
      почему? — **Найдено и исправлено (2026-12-02):** код фильтрует список
      документов по `counterpartyName` (AgentOrchestrator.onDocuments), но NLU-
      промпт описывал фильтры LIST_DOCUMENTS без контрагента — модель не
      извлекала слот, и часть запроса молча игнорировалась. Исправление:
      в `nlu-system.md` добавлен фильтр «контрагент» (counterpartyName/
      counterpartyUnp) к LIST_DOCUMENTS + бамп `nlu.cache.model-version`
      (суффикс +nlu3), чтобы старые кэш-записи без слота не переиспользовались.
      Живой прогон с моделью — за пользователем (демо/LLM недоступна в этой
      сессии); детерминированная часть (фильтр) покрыта тестами.
- [x] «Создай документ такой же на сумму 1500 и за 14.11» → бот переспросил
      сумму и контрагента, а ответ «1400бун Альфа» ушёл в поиск транзакций —
      **найдено и исправлено (2026-12-02):** (1) NLU слоты извлекала верно
      (docNumber/amountMinor/dateFrom — по трейсу), но `onCreateDocument`
      требовал всё заново и игнорировал docNumber; (2) ожидание деталей
      (`document.details`) не имело bypass — ответ улетал в другой интент;
      (3) частичные слоты (контрагент, записанный ранее) терялись; (4) висячее
      «Первые строки:» при 0 транзакций. Исправления в `AgentOrchestrator`:
      реквизиты контрагента берутся из документа-образца по номеру (справочник
      клиента, ADR-14, честный отказ если не найден); спрашивается только
      недостающее; контрагент сохраняется в `pending_step
      document.details:<имя>` и подставляется при ответе; bypass ожидания
      деталей → CREATE_DOCUMENT; дата документа из слота `dateFrom` (раньше —
      всегда сегодня, ASSUMPTION). Тесты: `DocumentFlowDbTest` (+3), регрессия
      1260/0/1.

---

## 9. Чек-лист самопроверки по критериям ТЗ (11/11 — прогон по коду)

| # | Критерий | Как проверяем | Где (конкретное место) |
|---|---|---|---|
| 1 | Цепочка шагов (поиск→платёж→прогноз) | e2e: 3 интента подряд, `SessionState` меняется корректно | `agent/AgentOrchestrator.java` (switch по `Intent`, `SessionState`); `PaymentFlowDbTest.fullCycle`, `ForecastHybridDbTest` |
| 2 | Платёж только после явного «да» | тесты «нет»/«молчание»/«да»; SQL: `payment_id` есть только при GRANTED | `AgentOrchestrator.onGranted` (инвариант 1); `V2__payment_result.sql` CHECK + `V1__init.sql` `ux_conf_granted`; `PaymentFlowDbTest` |
| 3 | Ошибка 500 | `mock.mode=error500` (+ админ-эндпоинт без рестарта): агент сообщает о сбое, 1 retry | `bank/MockBankAdapter.shouldFail` ERROR500 + `AgentOrchestrator.callWithRetry`; `bank/MockAdminController`; `MockBankAdapterTest`, `PaymentFlowDbTest` |
| 4 | Пустой поиск | `mock.mode=empty`: «ничего не найдено» + предложения уточнить | `MockBankAdapter.searchTransactions` EMPTY; `AgentOrchestrator.onSearch` EMPTY; `PaymentFlowDbTest.emptyMode` |
| 5 | Неоднозначность | низкая confidence / `AMBIGUOUS` → уточняющий вопрос, `AWAITING_CLARIFICATION` | `agent/nlu/NluExtractor` (confidence<0.6→AMBIGUOUS); `AgentOrchestrator.onAmbiguous`; `NluFallbackTest` |
| 6 | Логирование | каждый шаг в `trace_*`, сырые JSON сохранены | `trace/TraceService` (trace_step/api_call/evidence, сырые JSON); `MockBankAdapter` логирует каждый вызов; `MockBankAdapterTest.happyTraceLogsApiCallWithIsMockTrue` |
| 7 | Объяснимость | «почему?» собран из `trace_evidence`; модель только формулирует | `agent/Explainer` (детерминированно из `trace_evidence`); `ExplainabilityDbTest` |
| 8 | Пробелы без додумывания | `dataGaps` из анализа покрытия; `ASSUMPTION` помечен в ответе | `agent/forecast/ForecastCalculator.dataGaps` + `ASSUMPTION` в трейсе; `ForecastHybridDbTest` |
| 9 | Только синтетика | fixed-seed генератор + contracts fixtures; CI-линт масок удалён (ADR-11) | `bank/SyntheticDataGenerator` seed 0x5EED42 + `contracts/**`; `SyntheticDataGeneratorTest` |
| 10 | Данные не уходят в публичную LLM | единственный `LlmClient`; Ollama во внутренней сети без внешнего порта (ADR-1 + ADR-11) | `agent/llm/LlmClient` (единственная точка) → `OllamaLlmClient`; `docker-compose.yml` (ollama без `ports`) |
| 11 | Готовность к реальному API | профиль `mock`→`real` меняет только `base-url`/бин адаптера; мок-банк — реальный HTTP-сервис | `bank/BankPort` + `bank/http/HttpClientBankAdapter` (профиль `mock`); `mockBank/` (отдельный сервис); реальный API = тот же клиент с другим `base-url` |

> **Wave 5 (кэш NLU) — дополнительно:** каскад шагов 1–7 реализован в
> `agent/AgentOrchestrator.classify` + `agent/cache/{NluCache,NluValidator,CacheMetrics}`;
> миграция `V3__nlu_cache.sql` (pg_trgm, `nlu_cache_global/user`, `user_entities`,
> `CACHE_HIT`); прогрев `scripts/warmup-cache.sh`; метрики `GET /api/admin/cache/metrics`.
> Тесты `NluCacheStage1/2/3DbTest` — зелёные.

---

## 10. Как продолжить в новой сессии

Вставь в новую сессию:

> Прочитай `docs/TASK_MAP.md` — это карта задачи банковского AI-агента на мок-API.
> Продолжаем с Wave N, первый незавершённый пункт: `<пункт>`. Решения ADR-1…ADR-8
> и инварианты в файле обязательны (особенно: платёж только после явного «да»,
> только синтетические данные, Flyway + ddl-auto=validate, всё поверх интерфейса
> `ChatChannel`, текст в LLM отправляется как есть без масок — ADR-11).

Перед началом работы отметь в §7 текущий пункт как `[~]`, по завершении — `[x]`
и допиши в §8 ответы на решённые открытые вопросы.
