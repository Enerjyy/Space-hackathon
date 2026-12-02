# Отчёт: перереализация под API из архива + данные ×10 (2026-12-02)

Итог работы по `docs/DATASET_CHECKLIST.md`: Этапы 1–5 закрыты полностью,
Этап 6 (этот отчёт + коммиты) — закрыт этим документом.

---

## 1. Что извлечено из архива и как переложено в fixtures

`Хакатон.rar` распакован (bsdtar) в `docs/bank-api-spec/` (17 файлов, каталог в
.gitignore). Прочитаны все 14 docx (7 спецификаций API + 6 файлов данных +
1 docx-статусы): текст извлечён из `word/document.xml` и прочитан целиком.

Дословный перенос в `bank-api/fixtures/`:

| Файл архива (docx) | Fixture | Содержимое |
|---|---|---|
| Клиенты список | `clients.json` | 10 клиентов (2000000020…34) |
| Контрагенты + привязки | `counterparties.json` | 15 контрагентов CP-001…CP-015 (в т.ч. дубли CP-007/CP-010 по 2 записи) + `links` клиент↔CP (15) |
| Балансы счетов | `balances.json` | 15 балансов |
| Документы 6 клиентов | `documents-{clientId}.json` | 6 файлов, 30 документов (20→6, 21→4, 22→2, 30→8, 31→6, 32→4) |

Схемы контрактов — `contracts/bank-api/schemas/`, 15 JSON Schema:
клиент / clients-list, контрагент / counterparties-list +
counterparties-fixture (формат fixture с `links`), баланс / balances-list,
документ / documents-list / generated-documents, create-request / create-response,
patch-request, sign-request, и два формата ошибок архива дословно:
`error-flat` (`{timestamp,status,error,message,path}`) и `error-balance`
(`{timestamp,requestId,error:{code,message}}`).

Неровности docx сохранены как есть (не «улучшались»): дубли CP-007/CP-010,
расхождение счёта 2000000022 (`BY66…` в «Клиенты список» против `BY02…` в
«Балансы счетов»), клиент 2000000033 без контрагентов/документов, 2000000024 и
2000000034 без счетов, 2000000034 `bic=null`, 2000000024 `type.id=null`.
Добор всех этих неровностей — единообразно в `bank-api/generated/`
(см. §3), fixtures остаются дословными.

## 2. ADR-12…ADR-16 (коротко)

- **ADR-12** — новый слой рядом со старым, не замена: эндпоинты архива в
  `mockBank`, в `bankService` — `BankApiPort` + `HttpBankApiAdapter` (профиль
  `mock`) + in-memory fake для тестов; старые `transactions.search`,
  `payments.draft.*`, `forecast` и `BankPort` нетронуты. Прогноз остаётся на
  старой синтетике (в архиве нет истории операций — ADR-7).
- **ADR-13** — инвариант 1: `POST .../sign` вызывается только из `onGranted`
  при `ConfirmationState == GRANTED`; таблицы `document_draft` +
  `document_confirmation` (зеркало платёжных), partial unique index на одну
  GRANTED, CHECK `state='GRANTED' OR bank_document_id IS NULL`, TTL-джоба.
- **ADR-14** — реквизиты документа только из справочника контрагентов клиента
  (УНП точно / имя-подстрока; 0 или 2+ совпадений → уточняющий вопрос); счёт
  списания — из счетов клиента; слот `clientId`, иначе
  `bank.api.default-client-id` (2000000020) с пометкой ASSUMPTION;
  `signerId` — демо-константа 30700047, `signType=GOS_ECP`, signature —
  Base64-заглушка; статус «Отклонен» — id 17040 (в архиве только имя — допущение).
- **ADR-15** — данные ×10: генератор в `:shared`, фиксированный seed
  `0xBA2C2026L` (старый `0x5EED42` не тронут), результат коммитится в
  `bank-api/generated/`, побайтно детерминирован.
- **ADR-16** — в LLM уходит только текст пользователя; реквизиты подставляет
  код из `BankApiPort`, каждое поле ответа помечено `FactSource` в `trace_evidence`.

## 3. Данные ×10: что было → что стало

Генератор `:shared/.../bank/api/BankApiDataGenerator` (запуск
`./gradlew :shared:generateBankApiData`) читает fixtures и пишет
`bank-api/generated/{clients,counterparties,balances,documents}.json`.
Два прогона побайтно равны (shasum проверен, тест
`BankApiDataGeneratorTest.generatesDeterministicallyAndConsistently`).

Счётчики «было из архива → стало после мержа fixtures+generated»:

| Сущность | Из архива (fixtures, дословно) | Generated (добор) | Итого в `BankApiDataset` |
|---|---|---|---|
| Клиенты | 10 | 72 записи: 70 новых (2000000100…169) + 2 добор-версии существующих (24, 34) | **80** (10 id + 70 новых; по id 24/34 побеждает generated-добор) |
| Контрагенты | 15 (с дубликатами CP-007/CP-010) | 135 новых (CP-016…CP-152, без CP-011 — продолжение после дублей) + 15 links | **150** контрагентов, 150 links |
| Балансы | 15 | 87: по 1 на 70 новых клиентов, второй счёт у каждого 5-го (+10), добор 22 (BY66…)/24/34 | **102** |
| Документы | 30 (6 клиентов) | 270 (37 новых клиентов: 39×4 + 38×3), статусы 17000×81 / 17020×54 / 17040×27 / 17041×108 | **300**, все 4 статуса |

Крайности балансов: 18.00 / 95.00 / 110.00 и крупные до 1 250 000.00.
IBAN генерации — шаблон архива `BY\d{2}BPSB3012` + 16 цифр, ровно 28 символов.
Добор неровностей Этапа 1 в generated: 2000000022 — баланс на `BY66…`,
2000000024 — счёт + `type.id=2`, 2000000033 — 2 контрагента (CP-151/CP-152) +
документы, 2000000034 — счёт + `branch.bic=BPSBBY2X`.

## 4. Карта «старая функция → новая реализация»

| Старое | Судьба | Новое |
|---|---|---|
| `BankPort` (`transactions.search`, `payments.draft.*`, `forecast.get`) | сохранён как есть | регрессия; прогноз (ADR-7) продолжает работать на старой синтетике |
| `MockBankAdapter` (in-memory fake, профиль mock) | сохранён | рядом — `bank/api/HttpBankApiAdapter` → `mockBank` (эндпоинты архива); в тестах — `testsupport/InMemoryBankApiAdapter` поверх `BankApiDataset` |
| `CREATE_PAYMENT` / `CONFIRM_PAYMENT` | сохранены | регрессия; новый поток — `CREATE_DOCUMENT` (ADR-14) + PATCH + `POST .../sign` (ADR-13) |
| Подтверждение платежа (`payment_draft/confirmation`, TTL, автомат да/нет/TTL) | без изменений | документный путь — те же механизмы: `document_draft/document_confirmation`, `pending_step = document.sign:...` в `onConfirmPayment` |
| Режимы сбоев `mockbank.mode` | сохранены | расширены: per-operation `bankapi.*`, EMPTY/500/flaky для новых операций |
| Чат/клавиатуры/кэш NLU/прогноз/объяснимость | не тронуты | правки только переезд пакетов Boot 4 и снятие `@Transactional` в тесте web-канала |

## 5. Счётчики тестов

Разделение «старые/новые» — оценочное по записям волн в `TASK_MAP.md` §7
(на конец Wave 6: bankService 75, mockBank 11; точно посчитать по каждому классу
в задаче не требовалось, поэтому итоги считаются фактом, а расщепление — оценкой).

| Модуль | Старых тестов (до задачи, ≈) | Новых тестов (≈) | Итого (факт) | Скипы |
|---|---|---|---|---|
| `shared` | ~20 (Wave 2–6: контракты, адаптер, генератор, кэш-фикстуры) | ~1028 (`BankApiDataset*`, `BankApiContractFixturesTest`, `BankApiDataGeneratorTest`, Stage5 A/B/C-наборы, фейк-адаптер) | **1048** | 0 |
| `mockBank` | 11 (Wave 6) | ~21 новых + Wave 6 (`MockBankBankApiTest`: жизненный цикл, идемпотентность, негативы, режимы сбоев) | **32** | 0 |
| `bankService` | 92 (Waves 2–6) | ~32 (оркестратор-интенты, `DocumentFlowDbTest` — батарея D/D+ на 5 случайных клиентах, ограничение БД) | **124** | 1 — `BankServiceApplicationTests` (Testcontainers/контекст требует Docker/БД; скип существовал и раньше) |
| **Итого** | | | **1204** | **1** |

Полный прогон `./gradlew test --rerun-tasks` (2026-12-02): 0 падений, 1 скип.
Старые тесты не переносились и не ослаблялись; единственная правка старых —
обновлённые константы фикстур `MockBankBankApiTest` под форматы генерации
(тест-фикстура, не ослабление).

## 6. Исправления (было сломано → починено)

- Spring Boot 4: `AutoConfigureMockMvc`-тесты web-канала не поднимались из-за
  переезда пакетов → перенесены на новые пакеты Boot 4, снят лишний
  `@Transactional` в тесте web-канала (он мешал отдельному контексту).
- Схемы с `$id` уводили networknt в сеть → `$id` не используется, относительные
  `$ref` резолвятся от файла (как в Wave 1).
- Формат ошибки баланса в архиве отличается от остальных → два schema-файла
  (`error-balance`, `error-flat`), 404 отдаётся дословно в формате архива.
- `mb_documents`: вторая GRANTED-подтверждение и подпись без подтверждения
  исключены на уровне БД (CHECK + partial unique index, негативный SQL-тест).
- Идемпотентность: `idempotency_key` UNIQUE в `mb_documents`; ключ, занятый
  другой операцией → 409; повторные POST/PATCH/sign → тот же документ.

## 7. Компромиссы и допущения

- **17040**: в архиве нет id статуса «Отклонен» (только имя) — принят 17040
  (соседние id 17020/17041 из docx-статусов), зафиксирован в ADR-14.
- **Дефолт clientId**: сессия не привязана к клиенту архива; если слот `clientId`
  не извлечён — используется `bank.api.default-client-id` = 2000000020, каждый
  ответ с этим полем помечен `FactSource.ASSUMPTION` (`rule:default`).
- Счёт клиента 2000000022 расходится между docx — fixtures хранят оба значения
  дословно; API отдаёт согласованную версию (generated добор побеждает по id).
- `currency` балансов в архиве не указана — BYN (933); `serviceType=MOBILE_CLIENT`.
- Исполнение в моке мгновенное (`sign` → 17020 → 17041), детерминизм демо;
  полная цепочка сохраняется в `mb_document_status_history`.
- `signerId/signType/signature` — демо-константы (см. ADR-14).

## 8. Ограничения среды

- **Smoke веб-канала выполнен 2026-12-02**: Docker Desktop 4.101 в среде есть
  (при первичной оценке CLI не был виден из сессии — требовался путь
  `/Applications/Docker.app/Contents/Resources/bin`). Стек поднят,
  `ollama` контейнера не использовался — модель ходит на хост-Ollama
  (`LLM_BASE_URL=http://host.docker.internal:11434`). Прогон `/api/chat` на 3
  случайных клиентах: «покажи документы», «баланс», «мои контрагенты»,
  «статус документа», «создай платёжный документ…» → «да» → Исполнен,
  «нет» → Черновик, молчание → TTL. Найденные и исправленные при smoke дефекты:
  1) `/api/chat/messages` не был привязан к оркестратору (веб уходил в старый
  MockAssistantEngine) — добавлен мост `AgentAssistantEngine` (ADR-5), включается
  в compose через `CHAT_AGENT_ENGINE_ENABLED=true`; 2) список `/documents`
  валидировался fixture-обёрткой вместо массива спецификации — добавлена
  `documents-array.schema.json`; 3) NLU надумывал даты без упоминания в тексте —
  `sanitizeDateSlots` выбрасывает даты, отсутствующие в тексте;
  4) «да/нет» при ожидающем подтверждении обрабатываются детерминированно
  (bypass NLU), «нет» больше не классифицируется как OUT_OF_SCOPE.
  Компенсация пункта D (embedded PostgreSQL, 5 случайных клиентов) остаётся
  как интеграционная регрессия.
