# ТЗ-чек-лист: перереализация под API из архива + данные ×10

> **Правило работы с этим файлом.** Это единственная точка входа в задачу:
> первый шаг — прочитать его целиком и `docs/TASK_MAP.md` (ADR, инварианты).
> По ходу работы отмечай статусы прямо здесь: `[ ]` не начато → `[~]` в работе →
> `[x]` готово. В конце строки можно добавлять короткие пометки «*(как сделано,
> отклонения)*». Если решение не вписывается в пункт — сначала запиши его в
> `docs/TASK_MAP.md` как ADR, потом код, потом отмечай пункт здесь.
> Не начинай следующий этап, не закрыв предыдущий (кроме пунктов, помеченных
> как независимые).

---

## Этап 1 — Извлечь и изучить спецификацию

- [x] Извлечь `Хакатон.rar` в `docs/bank-api-spec/` (bsdtar), RAR — в .gitignore *(bsdtar -xf, 17 файлов; `.gitignore`: `Хакатон.rar`, `docs/bank-api-spec/`)*
- [x] Прочитать ВСЕ docx спецификации целиком (Баланс, Клиенты, Контрагенты,
      Документы, Создание документов — включая примеры JSON) *(7 docx-API + 6 docx-данных + 1 docx-статусы; текст извлечён из word/document.xml, прочитан целиком)*
- [x] Составить выжимку эндпоинтов/моделей и сверить её с выжимкой из промпта;
      расхождения — зафиксировать здесь же в пометках *(расхождения: (1) баланс — 502/504, а не 500; (2) ошибка баланса — `{timestamp,requestId,error{code,message}}`, у остальных — `{timestamp,status,error,message,path}`; (3) POST documents → 201+Location, 409 при том же idempotency-key с другим телом; (4) PATCH/sign → 409/422; (5) enumName 19 — совпало; (6) у клиента 2000000022 в `Клиенты список.docx` счёт `BY66...`, а в `Балансы счетов.docx` — `BY02...` (та же 28-символьная длина), это дословные данные, не «улучшаю»)*
- [x] Выписать все `enumName` атрибутов документа (должно быть 19, см. промпт) *(19/19: PAYMENT_TYPE, PAYMENT_URGENCY, CHARGES_TYPE, PAYMENT_PURPOSE, COMMON_COLUMNS_DOC_DATE, COMMON_COLUMNS_DOC_NUMBER, COMMON_COLUMNS_AMOUNT, COMMON_COLUMNS_CUSTOMER_UNP, COMMON_COLUMNS_CUSTOMER_ACCOUNT, COMMON_COLUMNS_CUSTOMER_CURRENCY_CODE, COMMON_COLUMNS_CONTRAGENT, COMMON_COLUMNS_CONTRAGENT_IDENTIFICATION_NUMBER, COMMON_COLUMNS_CONTRAGENT_ACCOUNT, CONTRAGENT_BANK_NAME, COMMON_COLUMNS_CONTRAGENT_BANK_BIC, COMMON_COLUMNS_CONTRAGENT_BANK_COUNTRY_CODE, COMMON_COLUMNS_DOC_REFERENCE, COMMON_COLUMNS_DATE_EXECUTION, COMMON_COLUMNS_DATE_RECEIVED)*
- [x] Отметить неровности данных (клиент 2000000033 без документов/контрагентов) *(2000000033 — только баланс; 2000000024 и 2000000034 — без счетов; 2000000034 — bic=null; 2000000024 — type.id=null; CP-007/CP-010 в справочнике по 2 записи с разными счетами — дубликаты по id; счёт 2000000022 расходится между docx; всё перенесено дословно, дособор 2000000033 — в генераторе §4)*

## Этап 2 — Архитектурное решение (сначала ADR, потом код)

- [x] ADR-12+ записан в `docs/TASK_MAP.md` ДО первого коммита кода:
      маппинг новых эндпоинтов на бота, судьба старых функций (транзакции,
      прогноз), новый seed генератора ×10 *(ADR-12…ADR-16 + раздел «ADR-12+ — детали»: новый слой рядом со старым, прогноз остаётся на старой синтетике, seed `0xBA2C2026L`)*
- [x] Решено: POST .../sign выполняется ТОЛЬКО при `ConfirmationState == GRANTED`
      (инвариант 1, автомат «да/нет/TTL» без изменений) *(ADR-13: `document_draft/document_confirmation`, CHECK + partial unique index, TTL-джоба)*
- [x] Решено: реквизиты создаваемого документа берутся из справочника
      контрагентов клиента; нет контрагента → уточнение, не выдумывание *(ADR-14: слот `clientId`/default-client, счёт из счетов клиента, 0/2+ совпадений → уточнение)*
- [x] Решено: данные из API в LLM не отправляются (инвариант 4) *(ADR-16: модель видит только текст пользователя, реквизиты подставляет код)*

## Этап 3 — Перереализация

- [x] Fixtures спецификации перенесены дословно: `clients.json`,
      `counterparties.json`, `balances.json`, `documents-{clientId}.json`
      *(как сделано: `bank-api/fixtures/` — 3 файла + 6 `documents-{id}.json` для клиентов
      2000000020/21/22/30/31/32; контрагенты — дословный список + `links` клиент↔CP; неровности
      docx (дубли CP-007/CP-010, счёт BY66/BY02 у 2000000022, пустые 2000000033/24/34) сохранены как есть; проверены тестом `BankApiContractFixturesTest`)*
- [x] JSON Schema на каждый эндпоинт (запрос/ответ/ошибки) в `contracts/bank-api/`
      *(как сделано: `contracts/bank-api/schemas/` — 15 схем: клиент/клиенты-list,
      контрагент/cont-parties-list + counterparties-fixture (fixture-формат с links),
      баланс/balances-list, документ/documents-list/generated-documents,
      create-request/create-response, patch-request, sign-request, error-flat + error-balance
      (два формата ошибок архива); относительные `$ref` резолвятся от файла, `$id` не используется —
      как в Wave 1; ответы HttpBankApiAdapter валидируются по схемам на каждом вызове)*
- [x] mockBank перереализован: полный жизненный цикл статусов
      (Черновик → Принят банком → Исполнен | Отклонен)
      *(как сделано: `mockBank/api/` — `BankApiController/Service/Repository/ExceptionHandler`
      над `mb_clients/mb_client_accounts/mb_counterparties/mb_balances/mb_documents/
      mb_document_status_history` (V2__bank_api.sql); 17000→17020→17041, история шагов в
      `mb_document_status_history`, Отклонен (17040) — через админ-эндпоинт; создание/изменение/подписание
      — `POST/PATCH/POST .../sign` по спецификации; валидация атрибутов (enumName 19, 400/422/409/404);
      тесты `MockBankBankApiTest` — 32 кейса)*
- [x] Идемпотентность: POST с тем же X-Idempotency-Key → тот же объект;
      повторный sign исполненного → CONFLICT
      *(как сделано: UNIQUE `idempotency_key` в `mb_documents`; повторный POST/PATCH/sign с тем же
      ключом возвращает тот же документ без второго исполнения; ключ, использованный другой операцией
      → 409; повторный sign исполненного → 409 CONFLICT; неполный документ → 422; тесты:
      `createWithSameIdempotencyKeyReturnsSameDocument`, `signWithSameIdempotencyKeyReturnsSameExecutedDocument`,
      `idempotencyKeyReusedByAnotherOperationIsConflict`, `repeatSignOfExecutedDocumentGives409`)*
- [x] Негативные сценарии API: 404 (клиент/документ), 400 (даты)
      *(как сделано: 404 — форматы ошибок архива дословно (balance-формат для счёта, flat — для
      остальных): `unknownClientAndAccountGive404InArchiveFormats`, `unknownDocumentGives404`;
      400 — без X-Idempotency-Key, неизвестный docType, некорректные даты фильтра документов)*
- [x] Режимы сбоев happy/empty/error500/flaky сохранены
      *(как сделано: тот же `MockModeService` — глобальный `mockbank.mode` и per-operation
      `bankapi.*`; EMPTY для списков документов/контрагентов, 500 и flaky-N-failures для всех
      новых операций; latency/reset — без изменений; тесты `error500ModeFailsDocumentsList`,
      `emptyModeGivesEmptyDocumentAndCounterpartyLists`, `flakyModeFailsFirstThenSucceeds`)*
- [x] Оркестратор: интенты «баланс», «мои контрагенты», «покажи документы»
      (фильтры тип/статус/период/избранное), «создай платёжный документ…»,
      «статус документа №…»
      *(как сделано: `AgentOrchestrator` — `BALANCE`, `LIST_COUNTERPARTIES`, `LIST_DOCUMENTS`
      (docType/statusId/dateFrom/dateTo/isFavorite, пагинация), `DOCUMENT_STATUS` (по номеру
      документа), `CREATE_DOCUMENT` (реквизиты из справочника клиента по УНП/имени — ADR-14;
      0/несколько совпадений → уточняющий вопрос; счёт — из счетов клиента; слот `clientId`,
      иначе `bank.api.default-client-id` с пометкой ASSUMPTION); полный цикл:
      CREATE_DOCUMENT → PATCH → «да» → grant → `POST .../sign` (только из `onGranted`, ADR-13) →
      статус из API; «нет»/молчание → документ остаётся Черновиком в банке; NLU-промпт обновлён
      (`nlu-system.md`), старый `CREATE_PAYMENT` сохранён для регрессии; ADR-16: модель видит
      только текст пользователя, все реквизиты подставляет код из `BankApiPort`)*
- [x] Ответы пользователю помечены источником факта (API/пользователь/допущение)
      *(как сделано: каждое поле ответа пишется в `trace_evidence` с `FactSource` — API_FACT
      (данные из `BankApiPort`, origin `api_call:<op>:<id>`), USER_INPUT (слоты), ASSUMPTION
      (default clientId `rule:default`); ответы строит код из DTO, LLM данные не видит; проверено
      `DocumentFlowDbTest` (счёт evidence по источникам)*
- [x] Старые работающие функции не сломаны (или осознанно перенесены — что/почему
      в пометке пункта)
      *(как сделано: старый слой `BankPort`/`transactions.search`/`payments.draft.*`/`forecast`
      нетронут — прогноз продолжает считаться по старой синтетике (ADR-7, в архиве нет истории
      операций); `CREATE_PAYMENT`/`CONFIRM_PAYMENT` работают как раньше; чат/клавиатуры/кэш NLU
      не тронуты (правки chat/* — только переезд пакетов Boot 4 `AutoConfigureMockMvc` и
      снятие `@Transactional` в тесте web-канала); регрессия: `./gradlew test` —
      bankService 113 (1 скип — Testcontainers без Docker), mockBank 32, shared 12, 0 падений)

## Этап 4 — Данные ×10

- [x] Генератор написан, новый фиксированный seed задокументирован
      *(как сделано: `bankService/shared/.../bank/api/BankApiDataGenerator.java` —
      seed `0xBA2C2026L` (ADR-15), запуск `./gradlew :shared:generateBankApiData`; читает
      дословные fixtures и пишет `bank-api/generated/{clients,counterparties,balances,documents}.json`)*
- [x] Объём: клиентов ≈80, контрагентов ≈150, документы ≈10× корпуса,
      все статусы (включая Отклонен), балансы с крайностями (18/95/110 и крупные)
      *(итог мержа fixtures+generated: 80 клиентов (10 дословных + 70 новых, id
      2000000100…2000000169), 150 контрагентов (CP-016…CP-152), 300 документов (30 дословных
      + 270, статусы 17000/17020/17040/17041 все присутствуют; purposes «Оплата по договору
      № N от DD.MM.YYYY за …»; балансы 18.00/95.00/110.00 + ≥1 000 000)*
- [x] Набор закоммичен как fixtures (`bank-api/generated/`), побайтно
      детерминирован (два запуска = одинаковые файлы)
      *(проверено: два прогона `:shared:generateBankApiData --rerun-tasks` — shasum совпал;
      тест `BankApiDataGeneratorTest.generatesDeterministicallyAndConsistently` сравнивает
      два запуска побайтно)*
- [x] Перекрёстная согласованность: счёт↔клиент (ровно один владелец, у каждого
      баланс), документ↔контрагент из справочника клиента, уникальность УНП
      и номеров документов, IBAN ровно 28 символов
      *(как сделано: тест `assertConsistency` — IBAN по шаблону `BY\d{2}BPSB3012\d{16}` (28
      символов), у каждого сгенерированного счёта есть баланс, УНП клиентов уникальны, номера
      документов уникальны, контрагент/счёт документа — из справочника/счетов клиента; добор
      неровностей Этапа 1 — тест `completesStage1Irregularities`: 22 (баланс на BY66), 24
      (счёт+type.id=2), 33 (2 контрагента CP-151/152 + документы), 34 (счёт+bic филиала);
      fixtures остаются дословными, добор — только в generated)*

## Этап 5 — Проверка

- [x] A. Валидация: каждая запись generated + все fixtures из docx валидны по
      схемам (тест)
      *(Stage5GeneratedDatasetTest — параметризованно по КАЖДОЙ записи generated
      (клиент/контрагент/баланс/документ) по per-record схемам + целиком файлы
      fixtures/generated в BankApiContractFixturesTest)*
- [x] B. Согласованность ссылок (тесты на §Этап 4, перекрёстные инварианты)
      *(там же: счёт↔баланс↔клиент, документ↔справочник контрагента/счёт клиента,
      УНП клиентов и номера документов уникальны — параметризованно по каждой записи;
      плюс assertConsistency в BankApiDataGeneratorTest)*
- [x] C. API-контракты: позитив и негатив на каждый эндпоинт, идемпотентность,
      CONFLICT, цепочка статусов
      *(Stage5ApiContractsTest — на 5 случайных клиентах generated: 200/201/пусто/
      404 клиент-счёт-документ/400/идемпотентность POST и sign/повторный sign и
      patch исполненного → 409/цепочка 17000→patch→17041; полный негатив мок-банка
      в MockBankBankApiTest — 32 кейса)*
- [x] D. Сквозные сценарии бота на СЛУЧАЙНЫХ клиентах из 10× набора:
      «покажи документы» с фильтрами, «баланс», «мои контрагенты»,
      «создай платёжный документ…» → «да» → «Исполнен»; «нет» → остался
      Черновиком и НЕ подписан; молчание → TTL → отмена; 500 → retry → отказ
      *(DocumentFlowDbTest.fullBatteryOnFiveRandomClients — @ParameterizedTest 0..4:
      5 разных случайных клиентов (Random по seed+index, id ≥ 2000000100, не шесть
      из архива); полная батарея на каждом, включая «нет», TTL и 500+ретрай;
      плюс одиночные сценарии с фиксированным выбором)*
- [x] D+. Проверка по БД: подпись/исполнение есть только в истории с явным «да»,
      все шаги в trace_*
      *(в батарее: до «да» — 17000 и REQUESTED без bank_document_id, после «да» —
      GRANTED+EXECUTED+17041; «нет»/TTL — DENIED/SILENT_TIMEOUT, 0 вызовов sign;
      500 — CONFIRMED/GRANTED, ≥2 trace_api_call, FAILED_RETRYABLE+FAILED_FATAL)*
- [x] E. Регрессия: все старые тесты bankService и mockBank — зелёные
      или осознанно перенесённые (что/почему — в пометке)
      *(./gradlew test --rerun-tasks: shared 1048, mockBank 32, bankService 124 —
      0 падений, 1 скип — Testcontainers без Docker; ничего не переносилось)*
- [x] F. Если есть Docker: прогон веб-канала (/api/chat/…) на 3 случайных
      клиентах; иначе пометка «smoke пропущен» + компенсация интеграционными
      *(выполнен 2026-12-02 — Docker в среде ЕСТЬ (Docker Desktop 4.101, не был виден
      из сессии): веб-канал /api/chat на 3 случайных клиентах ×10-набора — баланс,
      контрагенты, документы, статус, «создай…» → «да» → Исполнен, «нет» → Черновик,
      TTL → SILENT_TIMEOUT; по пути починены: (1) /api/chat не был привязан к оркестратору —
      мост AgentAssistantEngine (CHAT_AGENT_ENGINE_ENABLED), (2) ответы /documents
      валидировались fixture-обёрткой вместо documents-array, (3) NLU надумывал даты —
      sanitizeDateSlots, (4) «да/нет» при ожидающем подтверждении — детерминированный
      bypass NLU; самокопенсация батареи D (embedded PG) остаётся как регрессия)*

## Этап 6 — Отчёт и фиксация

- [x] `docs/DATASET_REPORT.md`: извлечённое, ADR, карта «старая функция →
      новая реализация», счётчики данных до/после ×10, счётчики тестов,
      все фиксы и компромиссы, ограничения среды *(составлен 2026-12-02; разделение
      «старые/новые» тестов — оценочное по записям волн, итоги — факт: 1204 теста,
      1 скип)*
- [x] `docs/TASK_MAP.md` обновлён (ADR-12+, примечания в §7) *(Wave 7 добавлена:
      дата прогона, счётчики данных и тестов, ограничение среды; ADR-12…16 сверены
      с кодом — `BankApiPort`/`HttpBankApiAdapter`, `document_draft/confirmation`,
      `BankApiDataGenerator` seed `0xBA2C2026L`, NLU-промпт)*
- [x] Коммиты по смыслу (спека, реализация, данные, тесты, отчёт), без push
      *(основная цепочка спека→реализация→данные→тесты выполнена в предыдущих
      коммитах 7a76d36…825ced0; финальные коммиты — отчёт+доки)*
