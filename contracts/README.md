# Контракты BankPort (§4 карты задачи)

Каждый JSON — самодостаточный пример с синтетическими данными; он же fixture
мока (`MockBankAdapter`, Wave 2) и он же тестовый fixture (`ContractFixturesTest`).

## Структура

- `schemas/` — JSON Schema (draft 2020-12):
  - доменные: `envelope`, `error`, `transaction`, `payment-draft`, `forecast`;
  - операционные: `schemas/ops/<операция>-{request,response}.schema.json`.
  - `$id` у схем не используется: относительные `$ref` резолвятся от файла.
- `transactions/search/`, `payments/draft.create|draft.confirm|draft.cancel/`,
  `forecast/get/` — fixtures request / response.ok / response.empty /
  response.error / (для confirm) response.conflict / (для forecast) response.partial.

## Конвенция для мока (Wave 2)

| Режим `mock.mode` | Какие fixtures отдаёт |
|---|---|
| `happy` | `response.ok.json` (для forecast — `response.ok.json`) |
| `empty` | `response.empty.json` |
| `error500` | `response.error.json` |
| `flaky` | 1-й вызов `response.error.json`, повторный — `response.ok.json` |

Валидация: каждый fixture обязан проходить по своей схеме — карта
fixture → схема зафиксирована в `ContractFixturesTest`.

## Синтетические данные (инвариант 3)

Счёт: `BY75SYNT00000000000000000001`; контрагенты: УНП `191000001`
(ООО «Синтетика Плюс»), `192000002` (ИП «Кофе и Точка»), `193000003`
(ООО «Поставщик-Синт»). Суммы — минорные единицы (копейки), валюта BYN.
Никаких реальных УНП/счётов/ФИО.
