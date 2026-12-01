вщ# План кэширования NLU-разбора (Wave 5)

> **Назначение файла.** Подробный план системы кэша для экономии вызовов тяжёлой
> LLM. Отдельная полноценная стадия **после демо (после Wave 4)** — так решено в
> команде. Новая сессия должна прочитать и этот файл, и `docs/TASK_MAP.md`
> (общие решения и инварианты живут там; тут — только кэш).
>
> **Статус: Wave 5 завершён — Stage 0–4 `[x]`.**
>
> Последнее обновление: 2026-12-01.

---

## 1. Главный принцип

**Кэшируется только результат понимания запроса** — `IntentRequest {intent, slots,
confidence}`. Никогда не кэшируется и не «переигрывается» исполнение:

- «перевести деньги ООО Ромашка» → из кэша мгновенно достаём intent + слоты →
  создаётся **новый** драфт → снова спрашивается подтверждение;
- подтверждение («да»/«нет») — **не NLU-фраза и не кэшируется никогда**; оно
  обрабатывается кодом оркестратора до любых кэшей (whitelist-шаг).

Экономия — только на вызове NLU-модели. Вся цепочка исполнения и подтверждения
проходит целиком как обычно.

## 2. ADR-11: данные пользователя в промпте — без маскирования

| Решение | В LLM отправляется **полный текст запроса как есть**, без масок/заглушек |
|---|---|
| Что отменяется | `PromptMasker` (Wave 3), CI-линт масок (ADR-9), тесты маскирования |
| Почему | Пользователь пишет УНП/IBAN/суммы/имена в **произвольных форматах** (пробелы, дефисы, «р.», «бел.руб», сокращения). Регэкс-маскирование гарантированно ловит не всё → инвариант даёт ложное чувство защищённости и при этом ломает качество разбора (модель видит искажённый текст, извлечение слотов хуже) |
| Чем защищаемся вместо этого | **Периметр, а не содержимое**: модель локальная в контуре (ADR-1), контейнер Ollama во внутренней сети compose, наружу не публикуется; `LlmClient` остаётся единственной точкой вызова; запрет вызова публичных облачных LLM проверяется архитектурно (нет другого клиента) |
| Условие возврата масок | Только если когда-нибудь появится облачная LLM — тогда маскирование вернётся как обязательный шлюз в `LlmClient` |

Следствие для существующего кода: `PromptMasker`, `PromptMaskingTest`,
`scripts/lint-prompt-masking.sh` и CI-линт **удаляются**; `NluExtractor`,
`Explainer` и трейс-запись `nlu.classify` переходят на сырой текст
(`maskedText rule:prompt-masking` из трейса исчезает — остаётся `rawText USER_INPUT`).

## 3. Каскад чтения кэша

```
текст пользователя
   │
   ▼ 1. НОРМАЛИЗАЦИЯ (код): lowercase, без пунктуации; norm_text — с одиночными
   │     пробелами; compact — БЕЗ пробелов
   ▼ 2. ТОЧНОЕ совпадение compact в ГЛОБАЛЬНОМ кэше          ← 0 LLM
   │     hit → IntentRequest-шаблон
   ▼ 3. ТОЧНОЕ совпадение (user_key, compact) в КЭШЕ ПОЛЬЗОВАТЕЛЯ ← 0 LLM
   │     hit → сохранённый IntentRequest
   ▼ 4. TRIGRAM-сходство norm_text (pg_trgm) → top-k кандидатов ← 0 LLM
   │     (сначала кэш пользователя, затем глобальный безслотовый)
   ▼ 5. ДЕТЕРМИНИРОВАННАЯ валидация слотов (код)              ← 0 LLM
   │     значения слотов кандидата сверяются с сущностями пользователя
   │     (known_counterparties); точное совпадение → hit
   ▼ 6. LLM-ВАЛИДАТОР (1 дешёвый вызов, короткий промпт: k кандидатов)
   │     REUSE(k) → выдать кэшированный IntentRequest
   │     DIFFERENT / UNSURE → шаг 7
   ▼ 7. ПОЛНЫЙ NLU-РАЗБОР (тяжёлая модель, сырой текст как есть — ADR-11)
         → записать в нужный уровень (правило §4) → инкремент hit_count
```

Шаги 1–5 полностью детерминированы (код + SQL), модель участвует только в 6–7.

## 4. Куда какой запрос пихать — детерминированное правило записи

Маршрутизация записи НЕ делается нейросетью — она выводится из результата полного
разбора (шаг 7):

| Результат разбора | Куда записываем |
|---|---|
| `slots == пусто` | **глобальный** кэш (`nlu_cache_global`) |
| `slots != пусто` | **кэш пользователя** (`nlu_cache_user`, scoped по `user_key`) |
| `OUT_OF_SCOPE` / `SMALL_TALK` | глобальный (безопасные шаблоны) |
| `AMBIGUOUS`, низкий confidence, подтверждённая ошибка разбора | **не кэшируется** |
| intent `CONFIRM_PAYMENT` и любые управляющие команды | **не кэшируется никогда** |

## 5. Схема БД (Flyway, миграция после Wave 4)

```sql
CREATE EXTENSION IF NOT EXISTS pg_trgm;

-- Глобальный кэш шаблонных фраз (без слотов, общие для всех пользователей)
nlu_cache_global (
  id BIGSERIAL PK,
  compact TEXT NOT NULL,              -- lowercase, без пунктуации и пробелов
  norm_text TEXT NOT NULL,            -- lowercase, одиночные пробелы (для trigram)
  intent TEXT NOT NULL,
  slots JSONB NOT NULL DEFAULT '[]' CHECK (slots = '[]'::jsonb),  -- всегда пусто
  hit_count INT NOT NULL DEFAULT 0,
  model_version TEXT,                 -- версия NLU-модели/промпта
  created_at, updated_at TIMESTAMPTZ,
  UNIQUE (compact)                    -- сам запрос и есть ключ-индекс
);
CREATE INDEX ix_global_trgm ON nlu_cache_global USING gin (norm_text gin_trgm_ops);

-- Локальный кэш пользователя (со слотами, строгий scope)
nlu_cache_user (
  id BIGSERIAL PK,
  user_key TEXT NOT NULL,             -- tg chat id (external_chat_id); веб позже — session id
  compact TEXT NOT NULL,
  norm_text TEXT NOT NULL,
  intent TEXT NOT NULL,
  slots JSONB NOT NULL,               -- recipient_unp, amount, ...
  hit_count INT NOT NULL DEFAULT 0,
  expires_at TIMESTAMPTZ NOT NULL,    -- TTL
  model_version TEXT,
  created_at, updated_at TIMESTAMPTZ,
  UNIQUE (user_key, compact)
);
CREATE INDEX ix_user_trgm ON nlu_cache_user USING gin (norm_text gin_trgm_ops);
CREATE INDEX ix_user_key ON nlu_cache_user (user_key);

-- Справочник сущностей пользователя для детерминированной валидации (шаг 5)
user_entities (
  id BIGSERIAL PK,
  user_key TEXT NOT NULL,
  entity_type TEXT NOT NULL,          -- 'counterparty' | 'account'
  canonical_value TEXT NOT NULL,
  synonyms JSONB NOT NULL DEFAULT '[]',
  UNIQUE (user_key, entity_type, canonical_value)
);

-- Источник факта для объяснимости
ALTER TYPE fact_source ADD VALUE IF NOT EXISTS 'CACHE_HIT';
```

Два индекса на таблицу — осознанно, они отвечают на разные вопросы:
`UNIQUE (user_key, compact)` — равенство (шаги 2–3, O(1));
`GIN trigram` — нечёткое сходство (шаг 4, поиск кандидатов). Заменить друг друга
они не могут.

## 6. Инварианты кэша (нарушать нельзя)

1. Кэшируется **только NLU-разбор**; подтверждение платежа всегда заново.
2. Кэш пользователя строго по `user_key`; перекрёстное использование запрещено.
   Глобальный принимает только записи с пустыми слотами (CHECK в схеме).
3. Инвалидация по `model_version`: смена модели или промпта NLU → записи с другой
   версией не матчатся и чистятся джобой.
4. TTL записей пользователя (настраиваемый; для демо — прогрев скриптом).
5. `AMBIGUOUS`, низкий confidence, подтверждённые ошибки разбора не кэшируются.
6. Управляющие фразы подтверждения не проходят через кэш (whitelist кодом раньше).
7. На «почему ты так решил?» агент честно называет источник `CACHE_HIT`
   («эту формулировку я уже разбирал — факты те же»), не выдаёт кэш за факт API.

## 7. Метрики (для демо и наблюдаемости)

- `cache_hit_rate` = hit'ы (шаги 2–6) / всего NLU-запросов;
- `llm_calls_saved` = сколько вызовов тяжёлой модели не произошло;
- счётчики инкрементируются **кодом** (`agent/cache/CacheMetrics`), привязываются к
  `trace_step` (step_type = `nlu.cache`, evidence `cache.*`);
- `GET /api/admin/cache/metrics` — текущий снапшот (+ запись в лог); `demo.sh metrics`;
- консольный/лог-снапшот метрик по завершении демо-сценария (`CacheMetrics.snapshotLog`).

## 8. Стадии реализации (после Wave 4)

### Stage 0 — Отмена маскирования (ADR-11) `[x]`
- [x] Удалить `PromptMasker`, `PromptMaskingTest`, `scripts/lint-prompt-masking.sh`, CI-шаг линта
- [x] `NluExtractor` / `Explainer` / trace `nlu.classify` → сырой текст (без maskedText)
- [x] Обновить шаги Wave 3 в `TASK_MAP.md` и чек-лист §9 (пункт 10 — теперь про контур)

### Stage 1 — Точный кэш (детерминированный) `[x]`
- [x] Миграция: таблицы + индексы + `pg_trgm` + `CACHE_HIT` (`V3__nlu_cache.sql`)
- [x] `NluNormalizer` (код): norm_text + compact
- [x] Каскад шаги 1–3: точный global → точный user → иначе полный разбор
- [x] Запись результата разбора в нужный уровень по правилу §4
- [x] Тесты: повторная фраза → 0 вызовов LLM; кэш не работает между пользователями;
      подтверждение не матчится кэшем; AMBIGUOUS не кэшируется
      (`NluCacheStage1DbTest` — написаны, НЕ запускались по границе задачи)

### Stage 2 — Fuzzy-кандидаты и валидация слотов `[x]`
- [x] Шаг 4: trigram-запрос top-k (порог similarity в конфиге) — `NluCache.findCandidates`
      (pg_trgm `similarity()`, `nlu.cache.similarity-threshold`, `nlu.cache.top-k`;
      сначала кэш пользователя, затем глобальный безслотовый)
- [x] Шаг 5: детерминированная валидация слотов по `user_entities` — `NluCache.validateSlots`
      (значение кандидата должно присутствовать в тексте запроса И быть в `user_entities`);
      `registerEntities` регистрирует контрагента/счёт при записи в кэш пользователя
- [x] Тесты: перефразированная фраза → hit без LLM; смена контрагента → DIFFERENT
      (`NluCacheStage2DbTest` — перефраз→hit, смена контрагента→miss, идемпотентность)

### Stage 3 — LLM-валидатор `[x]`
- [x] Шаг 6: короткий промпт с k кандидатами → REUSE/DIFFERENT/UNSURE — `agent/cache/NluValidator`
      + `prompts/cache-validator-system.md`; REUSE(k) выдаёт кэшированный IntentRequest
- [x] Недоступность модели валидатора → полный разбор (fallback безопасный) — `NluValidator`
      ловит `LlmUnavailableException`/невалидный вывод → `UNSURE`
- [x] Тесты: REUSE по перефразе; UNSURE → полный разбор; промпт-валидатор не содержит
      исполнения платежа (`NluCacheStage3DbTest`)

### Stage 4 — Прогрев и метрики `[x]`
- [x] Скрипт прогрева: demo-фразы → глобальный кэш; фразы со слотами → кэш демо-пользователя
      (`scripts/warmup-cache.sh`, `demo.sh warmup`)
- [x] Метрики §7 + вывод в лог — `agent/cache/CacheMetrics` (инкремент кодом, привязка к
      `trace_step.step_type='nlu.cache'`), `GET /api/admin/cache/metrics` + `demo.sh metrics`
- [x] Демо-сценарий: показать `llm_calls_saved` после повторов и перефразов (см. `docs/DEMO.md`)
