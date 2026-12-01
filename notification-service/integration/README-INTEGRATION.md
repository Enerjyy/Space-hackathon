# Интеграция сервиса уведомлений в PWA

Сервис — обычный REST: один POST-эндпоинт. Любой код (браузер, Node, Java, Python, curl) шлёт JSON — уведомление уходит во все включённые каналы (Telegram реально, SMS — заглушка в лог).

## Рекомендуемая схема

```
PWA (браузер) → бэкенд приложения → POST http://localhost:8080/api/v1/notify
```

Через свой бэкенд надёжнее (токен бота никому не виден, CORS не нужен).
Если фронт зовёт сервис **напрямую** — тоже работает: CORS уже включён, разрешённые origin настраиваются в `application.yml` (`notification.cors.allowed-origins`, по умолчанию `*`).

## Node.js / бэкенд приложения

Клиент рядом: `integration/notification-client.js` (ES-модуль, Node 18+).

```js
import {
  sendNotification, notifyDocStatusChanged, notifyBalanceChanged,
  notifySignRequired, notifyCustom,
} from "./notification-client.js";

// 1. Универсальный вызов
const report = await sendNotification({
  eventType: "DOC_STATUS_CHANGED",
  clientId: 2000000030,
  payload: { docNumber: "2026136", docDate: "20.11.2026", status: "Исполнен" },
});
console.log(report.text, report.results);

// 2. Тот же результат — готовыми хелперами
await notifyDocStatusChanged({ docNumber: "2026136", docDate: "20.11.2026", status: "Исполнен" });
await notifyBalanceChanged({ account: "BY02BPSB...", oldBalance: "85642.00", newBalance: "55200.00", currency: "BYN" });
await notifySignRequired({ docNumber: "2026112", deadline: "25.11.2026" });
await notifyCustom("Платёж отправлен!");
```

Ответ (HTTP 202): `{ "text": "...", "results": [{ "channel": "telegram", "success": true, "error": null }, ...] }` — можно показать пользователю, доставлено ли.

Если ваш стек не JS — то же самое обычным HTTP-запросом (curl-эквивалент):

```bash
curl -X POST http://localhost:8080/api/v1/notify \
  -H "Content-Type: application/json; charset=utf-8" \
  --data-binary @event.json
```

## Браузер / фронт PWA

```js
import { notifyCustom } from "./notification-client.js";

await notifyCustom("Заявка принята!");
```

Или обычный fetch (модуль — просто обёртка над ним):

```js
await fetch("http://localhost:8080/api/v1/notify", {
  method: "POST",
  headers: { "Content-Type": "application/json" },
  body: JSON.stringify({ eventType: "CUSTOM", payload: { text: "Заявка принята!" } }),
});
```

## Быстрая проверка в браузере

Когда сервис запущен, откройте **http://localhost:8080/test-page.html** — страница с кнопками для всех типов событий и отчётом доставки. Живёт в самом сервисе (same-origin), работает всегда.

## Фоновые события (триггеры)

Сейчас триггеры — заглушки: ручной REST (`sendNotification`) и демо-таймер (`notification.stub.scheduled-enabled: true`).

Когда появится реальный источник событий (поллер статусов банковских документов и т.п.), он подключается на стороне СЕРВИСА — интерфейс `TriggerSource` (см. главный README): ваш бэкенд может вообще не дёргать REST, а сервис сам будет узнавать о событиях.

## Переменные окружения / деплой

Адрес сервиса задаётся один раз: `NOTIFICATION_SERVICE_URL` в `notification-client.js`, либо аргументом `baseUrl` в каждом вызове.
