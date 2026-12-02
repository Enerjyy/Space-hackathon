# ТЗ-чек-лист: нечёткий поиск по неполному запросу (варианты от модели + LIKE в БД + кнопки)

> **Правило работы с этим файлом.** Первый шаг — прочитать его целиком и
> `docs/TASK_MAP.md` (ADR-1…ADR-16, инварианты 1–5, §7). По ходу работы отмечай
> статусы прямо здесь: `[ ]` не начато → `[~]` в работе → `[x]` готово. В конце
> строки — короткие пометки «*(как сделано, отклонения)*». Если решение не
> вписывается в пункт — сначала запиши его в `docs/TASK_MAP.md` как ADR, потом
> код, потом отмечай пункт здесь. Не начинай следующий этап, не закрыв
> предыдущий. Промпты по этапам — `docs/FUZZY_SEARCH_STAGE_PROMPTS.md`.

---

## 0. Задача (формулировка)

Сейчас бот понимает запросы, только если данные названы точно (номер документа,
точный УНП/имя контрагента). Нужно: **по неполному/неточному запросу** («найди
платёж белтрансу», «документ за такси») находить **всё, что есть** — платежи,
драфты платежей, документы (включая черновики), контрагентов, клиентов/счета.

Механика по ТЗ:

1. **Модель** (нейронка) из запроса пользователя, когда данные там неполные,
   выдаёт **набор вариантов, как ещё может называться искомая штука**
   («белтранс» → `БелТранс`, `ОАО "Белтрансгаз"`, `белтрансгаз`, УНП-подобные
   варианты — только из текста пользователя, без выдумывания данных).
2. **Поиск по БД — LIKE**: код ищет варианты по БД оператором `ILIKE '%…%'`
   по всем поисковым полям сущностей. Модель БД не касается и API не вызывает
   (инвариант 2).
3. **Несколько совпадений → список кнопок**: если найдено несколько — выводится
   нумерованный список + клавиатура кнопок (существующий механизм chat-слоя);
   пользователь выбирает — сценарий продолжается с выбранной сущностью.
   Одно совпадение → сразу ответ; ноль → честное «не нашёл» + подсказка
   (не выдумывать).

Ограничения (обязательны): ADR-11/ADR-16 (в LLM уходит только текст
пользователя; данные API/БД в промпт не попадают), инвариант 1 (подписание
только по GRANTED — поиск это не трогает), всё поверх `ChatChannel` (ADR-5),
Flyway + `ddl-auto=validate` (ADR-4), wrapper Gradle 9.8.2, без push.

## 0.1. Что уже есть (не изобретать заново)

- **Кнопки**: `chat/service/KeyboardService`, `chat/repo/ButtonPressRepository`,
  `ChatService.createAssistantMessage(..., keyboard)`, reply-кнопки
  (текст = label кнопки) и callback-кнопки (`POST /api/chat/messages/callback`);
  клавиатура хранится в `chat_message.keyboard_json`, прессы в `button_press`.
  Оркестратор пока возвращает голый текст — нужен мост «оркестратор → клавиатура».
- **Ожидание выбора**: механика `chat_session.pending_step`
  (`document.sign:<draftId>:<confirmationId>`) — по аналогии добавляется
  `search.pick:<...>`.
- **Данные для поиска**: мок-банк `mb_clients/mb_client_accounts/
  mb_counterparties/mb_balances/mb_documents` (атрибуты документов — JSONB
  `attributes[{enumName,value}]`); локально в bankService: `payment_draft`,
  `document_draft`. Единая точка чтения — `BankApiDataset`.
- **NLU**: один constrained-JSON вызов `NluExtractor` (`nlu-system.md`),
  кэш NLU Stage 1–4 (кэшируется готовый `IntentRequest` — слоты поедут вместе
  с ним).
- **Трейс/факты**: `TraceService` (`trace_step/trace_api_call/trace_evidence`),
  `FactSource` (`API_FACT/USER_INPUT/ASSUMPTION/LLM_INFERENCE`).
- **Режимы сбоев мока**: `mockbank.mode` happy/empty/error500/flaky (+ per-op),
  ретрай 5xx — в оркестраторе (`callApiWithRetry`).

## 0.2. Ключевые решения, которые надо принять (ADR-17, Этап 1)

- Где LIKE: новый поисковый эндпоинт мок-банка с `ILIKE` в SQL (включая поиск
  по values JSONB атрибутов документов) + локальный `ILIKE` по
  `payment_draft`/`document_draft` в bankService; результаты мержит код.
- Какие поля искать по каждой сущности (зафиксировать список в ADR).
- Как модель выдаёт варианты: расширить constrained-JSON вывод NLU слотами
  `searchQuery`/`searchVariants` (тот же один вызов LLM, без второго запроса).
- Как кнопки доходят до каналов: структурированный ответ оркестратора
  (текст + клавиатура) через новый тип результата, каналы рендерят по-своему
  (web — keyboard_json, telegram — reply-keyboard).
- Лимит кнопок (например 8) и поведение при переполнении.

---

## Этап 1 — Архитектура: ADR-17 + контракты поиска

- [x] ADR-17 записан в `docs/TASK_MAP.md` ДО кода: границы фичи, поисковые поля
      по сущностям, способ выдачи вариантов моделью (тот же NLU-вызов),
      мост клавиатуры, лимиты; судьба старых интентов (никто не сломан);
      сверка с инвариантами 1–5 (поиск не подписывает и не создаёт)
      *(как сделано: строка ADR-17 в таблице §2 TASK_MAP; границы = новый
      intent `FIND_ANYTHING`, read-only; слоты `searchQuery`/`searchVariants`
      в тот же один вызов `NluExtractor` + фолбэку без модели — прямой LIKE;
      мост = структурированный ответ {текст + кнопки}, каналы рендерят сами;
      `pending_step search.pick:<matchRef>`; лимит 8 кнопок, переполнение →
      «…и ещё N — уточните запрос»; сверка с инвариантами записана в ADR:
      модель не ищет в БД и не вызывает API, API-данные в LLM не уходят
      (ADR-16), подписание только по GRANTED — поиск инвариант 1 не трогает)*
- [x] JSON Schema нового поискового эндпоинта(ов) в `contracts/bank-api/`
      (запрос: q + типы сущностей; ответ: список совпадений с типом, id,
      отображаемым названием и полями; ошибки: error-flat/error-balance)
      *(как сделано: `contracts/bank-api/schemas/universal-search-request.schema.json`
      — `q` 1..256, опциональные `entityTypes` (банковские типы DOCUMENT/
      COUNTERPARTY/CLIENT/ACCOUNT — платежи/драфты ищутся локально в
      bankService, в запрос мока не входят) и `limit` ≤ 50;
      `universal-search-response.schema.json` — `matches[]` {entityType, id,
      title, fields: карта строк}; схемы без `$id`, относительные `$ref` —
      как в Wave 1; ошибки переиспользуют существующие error-flat/error-balance)*
- [x] Зафиксирован список поисковых полей каждой сущности (документы:
      назначение, номер, контрагент, УНП контрагента, счёт/банк контрагента,
      DOC_REFERENCE; платежи/драфты: получатель, УНП, назначение, счёт;
      контрагенты: имя, УНП, счёт, банк; клиенты: имя, УНП; счета: номер)
      *(как сделано: список зафиксирован в ADR-17)*

## Этап 2 — Поисковый слой: ILIKE в БД

- [x] mockBank: поисковый эндпоинт с `ILIKE` в SQL по колонкам и по
      `attributes` JSONB; пустой q → 400; режимы сбоев сохранены;
      тесты мока (частичное слово, регистр, много совпадений, 0, 400)
      *(как сделано: `POST /api/v1/search` в `BankApiController` — ILIKE по
      колонкам `mb_clients`/`mb_counterparties`/`mb_client_accounts`/
      `mb_balances` и по values JSONB `attributes` документов (7 поисковых
      реквизитов ADR-17); пустой q/пустое тело → 400 в формате архива;
      режимы через `MockModeService` (per-op ключ `universal-search`): EMPTY →
      пустой список, ERROR500/FLAKY → 500, latency сохранён; регистр
      сворачивается `translate(lower(...))` — работает на локали C embedded PG,
      см. ADR-17 детали в TASK_MAP; тесты `MockBankUniversalSearchTest` — 15 кейсов)*
- [x] bankService: `BankApiPort.OP_UNIVERSAL_SEARCH` + реализация в
      `HttpBankApiAdapter` (валидация по схеме, trace_api_call) + in-memory
      fake в `InMemoryBankApiAdapter`
      *(как сделано: `OP_UNIVERSAL_SEARCH = "bankapi.search.universal"`, метод
      `universalSearch(UniversalSearchRequest)`; HTTP-адаптер валидирует ответ по
      `universal-search-response.schema.json` и пишет каждый вызов в
      `trace_api_call`; 4xx/5xx — общий `parseError` (пустой q → 400
      `BAD_REQUEST`); fake — та же семантика поверх того же `BankApiDataset` +
      `failNext/failAlways(OP_UNIVERSAL_SEARCH)`; DTO поиска — в `:shared`
      `bank/api/UniversalSearchRequest|Response|Matches`)*
- [x] Локальный поиск по `payment_draft`/`document_draft` (ILIKE, JdbcTemplate)
      и мерж с ответом банка; пометка источника каждой находки
      (банковская/локальная)
      *(как сделано: `agent/search/LocalSearchService` — ILIKE по получателю/
      УНП/назначению/счёту платежа и контрагенту/УНП/назначению/номеру/счетам
      документа; `UniversalSearchService` мержит банк+локально с дедупликацией
      по (source, entityType, id) и лимитом ≤ 50; находка
      `SearchHit{entityType,id,title,fields,source}`, источник
      `SearchSource.BANK|LOCAL` — уйдёт в FactSource на Этапе 3; ошибка банка не
      глушит локальные находки — `SearchResult.error` для честного отказа)*
- [x] Тесты слоя: embedded PG — поиск по всем типам сущностей, регистр/частичное
      совпадение, 0 совпадений, лимит выдачи, пустой запрос
      *(как сделано: `agent/search/UniversalSearchServiceDbTest` — 8 кейсов на
      embedded PG: все типы сущностей через fake, частичное слово/регистр, 0
      совпадений, пустой запрос, локальные черновики LOCAL, мерж, дедупликация
      счета, лимит, сбой банка (failAlways → error + только локальные находки))*

## Этап 3 — Модель, оркестратор, кнопки

- [x] NLU-промпт: слоты `searchQuery` + `searchVariants` (варианты из текста
      пользователя: склонения, аббревиатуры, уточнения; без данных API —
      ADR-16); тест фолбэка без модели (нет вариантов → один прямой LIKE)
      *(как сделано: промпт дополнен интентом `FIND_ANYTHING` и слотами
      `searchQuery`/`searchVariants` — массив 2–5 строк, каждый вариант строится
      только из слов сообщения, без справочников/БД/API (ADR-16), пример в
      промпте; `NluExtractor` — `FIND_ANYTHING` в KNOWN_INTENTS, массив из
      вывода модели склеивается в один строковый слот `\n`-join (так он едет
      и через кэш); фолбэк — в оркестраторе: нет слотов → один прямой поиск по
      `searchQuery`/сырому тексту, ровно 1 вызов поиска (тест
      `fallbackWithoutModelMakesSingleDirectSearchOnRawText`); разбор массива —
      тест `nluJoinsVariantArrayIntoSingleSlotAndAcceptsFindAnything`)*
- [x] Оркестратор: интент `FIND_ANYTHING` — варианты → поиск (по каждому
      варианту ILIKE, дедупликация) → 1 совпадение: ответ с FactSource;
      2+: список + клавиатура кнопок + `pending_step search.pick`;
      0: честное «не нашёл» + подсказки
      *(как сделано: `AgentOrchestrator.onFindAnything` — варианты = searchQuery
      + searchVariants (дедупликация вариантов без учёта регистра), по каждому
      `UniversalSearchService.search` (банк+локально, Этап 2) c честным ретраем
      5xx (1 повтор); мерж дедуплицирует по (source, entityType, id);
      1 совпадение → `describeHit` сразу (документ → статус, контрагент →
      реквизиты, платёж/драфт → статус; только поля находки, ничего не
      додумываем); 2–8 → нумерованный список + кнопки + `search.pick:<batchId>`
      + `AWAITING_CLARIFICATION`; >8 → 8 кнопок + «…и ещё N — уточните запрос»
      (тест `moreThanEightMatchesShowEightButtonsAndOverflowNote`); 0 → «ничего
      не нашлось… это честный пустой ответ» + подсказки; сбой банка без
      локальных находок → честный отказ)*
- [x] Выбор из кнопок: reply-кнопка (текст = label) и callback — оба пути
      возвращают пользователя в сценарий с выбранной сущностью (документ →
      статус, контрагент → реквизиты, платёж → статус драфта); TTL выбора —
      обычный
      *(как сделано: новый тип результата `AgentReply{текст + кнопки}` — мост
      «оркестратор → клавиатура», каналы рендерят сами (ADR-5): web — кнопки в
      `chat_message.keyboard_json` (callback payload
      `search.pick:<batchId>:<seq>`, мост в `AgentAssistantEngine`), Telegram —
      reply-keyboard через `MessageSender.send(chatId, text, labels)`
      (label = текст, `TelegramChatChannel`); reply-путь — детерминированный
      bypass в `handleTextReply` (`resolvePendingPick`: номер из списка или
      fold-равенство label — без модели), callback-путь —
      `AgentOrchestrator.handlePickCallback` из `/messages/callback`;
      совпадения пакета хранятся в новой таблице `search_offer` (V6, поля
      находки — JSONB, чтобы ответ после выбора был полным); выбор возвращает
      `describeHit` выбранной сущности; TTL — `ConfirmationSweepJob`
      (`sweepExpiredPicks` в `SearchOfferRepository`, тот же TTL, что у
      подтверждений) + при истёкшем выборе честное сообщение и сброс сессии
      (тесты `expiredPickResetsSessionWithHonestMessage`,
      `sweepJobClosesExpiredPicks`); сценарий после выбора — тесты
      `pickByReplyLabelResumesScenarioWithChosenEntity`,
      `pickByNumberAndByCallbackPayloadBothWork`)*
- [x] Каждая находка и выбор в `trace_evidence` (API_FACT/USER_INPUT/
      LLM_INFERENCE с origin); проверка взаимодействия с кэшем NLU
      (варианты едут вместе с кэшированным IntentRequest)
      *(как сделано: варианты — `slot.searchVariants` LLM_INFERENCE origin
      llm:nlu (при кэш-hit — origin cache:<level>), `searchQuery` — USER_INPUT
      (дословно из текста, ADR-16); каждая находка — `search.hit` API_FACT c
      origin `api_call:bankapi.search.universal:<id>` (банк) или
      `local:<type>:<id>` (локальные черновики) — тест
      `hitEvidenceCarriesHonestOriginsForBankAndLocalSources`; выбор —
      `search.picked` USER_INPUT origin message:<id>; кэш NLU: слоты едут в
      `nlu_cache_user` вместе с IntentRequest (тест
      `variantsRideWithCachedIntentRequestAndTextChangedMisses`),
      `NluCache.validateSlots` дополнительно требует presence `searchQuery`
      в новом тексте — смена запроса → детерминированный miss, как в Stage 2)*

## Этап 4 — Проверка и фиксация

- [x] E2E-тесты: «найди платёж белтрансу» → несколько → кнопки → выбор → ответ;
      единственное совпадение сразу; ноль совпадений; 500 мока → ретрай →
      честный отказ; «статус документа» по выбранной из кнопок сущности
      *(как сделано: `FindAnythingE2eTest` на embedded PG — полный сценарий
      «найди платёж белтрансу» с faked LLM: 1 вызов NLU → варианты → оба
      черновика найдены → 2 кнопки → выбор reply-кнопкой → ответ по сущности +
      FactSource-разметка в trace_evidence (search.hit API_FACT, search.picked
      USER_INPUT, варианты LLM_INFERENCE); 500 → 1 ретрай → успех (ровно 2
      вызова поиска); 500 оба раза → ретрай → честный отказ (ровно 2 вызова,
      запрос без локальных находок — иначе черновики отвечают и при сбое
      банка); выбор банковского документа из кнопок → статус из полей находки
      → «статус документа» по номеру работает через API. Единственное
      совпадение / ноль честно / TTL-молчание / sweep — покрыты в
      `FindAnythingDbTest` (singleMatch…, zeroMatches…, expiredPick…,
      sweepJob…), здесь не дублируются)*
- [x] Инварианты: модель не ищет в БД и не вызывает API (тест), API-данные
      не уходят в LLM (проверка промптов), подписание по-прежнему только
      после GRANTED
      *(как сделано: `ModelBoundaryTest` — структурные проверки по исходникам
      (VERIFY_PROMPT §3 п.11): слои nlu/llm не ссылаются на
      порты/поиск/JDBC; прямой HTTP только в agent/llm, bank/ и
      chat/telegram, Ollama-эндпоинт (11434) только в agent/llm; вызовы
      UniversalSearchService/OP_UNIVERSAL_SEARCH только из оркестратора,
      поискового слоя и bank/api; реквизиты (УНП/IBAN) из bank-api/generated
      не встречаются в prompts/*.md, PromptTemplates и NluExtractor
      (ADR-16/ADR-11). Подписание после GRANTED — прежние тесты зелёные
      (`DocumentFlowDbTest`: «нет»/«молчание» → 17000, «да» → 17041,
      CHECK в БД; `PaymentFlowDbTest`))*
- [x] Регрессия: полный `./gradlew test` (bankService + mockBank + shared)
      зелёный; старые интенты не сломаны; падения классифицировать
      (баг кода/баг теста/среда/флак — 3 ретрая)
      *(как сделано: прогон 2026-12-02 — 1257 тестов, 0 падений, 1 скип
      `BankServiceApplicationTests` (требует живую БD/Docker — среда, skip
      по существующему enabled-условию, компенсация DB-тестами на embedded
      PG); старые интенты покрыты прежними тестами — зелёные)*
- [x] Чек-лист закрыт ([x] с пометками), `docs/TASK_MAP.md` обновлён (ADR-17,
      §7/§8), коммиты по смыслу (ADR+схемы, поисковый слой, NLU+оркестратор,
      тесты) — без push
      *(как сделано: TASK_MAP — блок «ADR-17 — детали реализации Этапа 4»;
      примечание о прогоне в §7; коммиты: тесты Этапа 4, доки; push нет)*
