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

## Онбординг пользователей (глубокая ссылка)

Чтобы уведомления приходили **в личный чат каждого пользователя**, без ручного сбора chat_id:

```js
import { getTelegramOnboardingLink, sendNotification } from "./notification-client.js";

// 1. Где-то в настройках/профиле PWA — кнопка «Включить уведомления в Telegram»:
const link = await getTelegramOnboardingLink(userId);
// → https://t.me/<ваш_бот>?start=<userId>

// 2. Пользователь кликает, открывается чат с ботом → сервис автоматически
//    связывает userId с chat_id и присылает пользователю «✅ Аккаунт привязан».

// 3. Дальше просто передавайте clientId — сообщение уйдёт в личный чат пользователя:
await sendNotification({ eventType: "DOC_STATUS_CHANGED", clientId: userId, payload: { /* ... */ } });
```

Условие: в `application.yml` задан `notification.telegram.bot-username` (username бота без @).
Связки хранятся в памяти сервиса — после его перезапуска пользователь должен перейти по ссылке ещё раз.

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

## Подтверждение операций через Telegram (SMS): интеграция для бэкенда агента

По ТЗ любое действие с деньгами требует явного подтверждения (критерий «Безопасность и подтверждение»). Реализация — «вариант доставщика»: **бэкенд агента сам генерирует код и хранит его**, мой сервис только доставляет сообщение с кодом в личный чат предпринимателя.

Порядок в цепочке агента: показать реквизиты → отправить код → дождаться ввода → только потом вызывать sign-API банка. Без подтверждения sign не дёргается.

```js
// 1. Агент собрал черновик и показал реквизиты → бэкенд генерирует код
const code = generateSixDigitCode();            // своя функция
await saveOtp(userId, code, ttlMinutes(5));    // своя логика хранения и попыток

// 2. Доставка кода клиенту через сервис уведомлений
await notifyCustom(
  `🔐 Подтверждение операции\n` +
  `Платёж ${amount} BYN → ${recipient} (${purpose})\n` +
  `Код подтверждения: ${code}\n` +
  `Код действует 5 минут. Если вы не выполняли операцию — не вводите код.`,
  { clientId: userId },
);

// 3. Клиент вводит код в чате → бэкенд проверяет (своя логика)
// 4. Успех → фиксируем факт подтверждения в структурированный лог → вызываем sign-API банка
```

curl-эквивалент (для любого стека):

```bash
curl -X POST http://localhost:8080/api/v1/notify \
  -H "Content-Type: application/json; charset=utf-8" \
  -d '{ "clientId": 2000000030, "eventType": "CUSTOM",
        "payload": { "text": "🔐 Подтверждение операции\nПлатёж 5000.00 BYN → ООО «Ромашка»\nКод подтверждения: 548503" } }'
```

Ответ: `results[].channel: "telegram", success: true` — значит доставлено. Куда именно — определяется автоматически: chat_id привязанного пользователя (по `clientId` из глубокой ссылки), иначе дефолтный чат из конфига.

Чек-лист для бэкенда (чтобы закрыть критерий жюри на 12/12):
- код живёт 5 минут, максимум 3 попытки ввода;
- **факт подтверждения пишется в структурированный лог** (JSON: userId, операция, код-верный?, timestamp) — это проверяемый сценарий жюри №4;
- сам код в логи не пишем;
- на «нет» и молчание sign-API не вызывается;
- реквизиты (сумма, получатель, назначение) показываются ДО отправки кода.

SMS: тот же вызов уходит и в SMS-канал, если включить `notification.sms.enabled` (заглушка пишет в лог; реальный шлюз подключается заменой одного класса — интерфейс `NotificationChannel`).

## Быстрая проверка в браузере

Когда сервис запущен, откройте **http://localhost:8080/test-page.html** — страница с кнопками для всех типов событий и отчётом доставки. Живёт в самом сервисе (same-origin), работает всегда.

## Фоновые события (триггеры)

Сейчас триггеры — заглушки: ручной REST (`sendNotification`) и демо-таймер (`notification.stub.scheduled-enabled: true`).

Когда появится реальный источник событий (поллер статусов банковских документов и т.п.), он подключается на стороне СЕРВИСА — интерфейс `TriggerSource` (см. главный README): ваш бэкенд может вообще не дёргать REST, а сервис сам будет узнавать о событиях.

## Переменные окружения / деплой

Адрес сервиса задаётся один раз: `NOTIFICATION_SERVICE_URL` в `notification-client.js`, либо аргументом `baseUrl` в каждом вызове.
