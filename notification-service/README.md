# notification-service

Сервис уведомлений для хакатона: по триггеру отправляет сообщения в **Telegram** (реально, через Bot API) и **SMS** (заглушка — пишет в лог). Триггер пока представлен заглушками, которые легко заменить на реальные.

Стек: Java 17, Spring Boot 3, Maven.

> **Интеграция с PWA/бэкендом:** см. `integration/README-INTEGRATION.md` — там готовый JS-клиент (`integration/notification-client.js`) и инструкция для бэкенда. Быстрая проверка в браузере: http://localhost:8080/test-page.html (когда сервис запущен).

## Быстрый старт

### 1. Создайте Telegram-бота

1. В Telegram напишите [@BotFather](https://t.me/BotFather): команда `/newbot`, задайте имя.
2. BotFather выдаст **токен** вида `1234567890:AAE...` — сохраните.
3. Узнайте свой **chat_id**: напишите [@userinfobot](https://t.me/userinfobot) — он ответит вашим `Id`.
4. **Обязательно отправьте боту любое сообщение** (нажмите Start) — бот не может писать вам первым.

### 2. Вставьте токен и chat_id

В `src/main/resources/application.yml`:

```yaml
notification:
  telegram:
    enabled: true
    bot-token: "1234567890:AAE..."   # токен от @BotFather
    chat-id: "12345678"               # ваш chat_id от @userinfobot
  sms:
    enabled: false                    # SMS-заглушка (пишет в лог) — можно включить для демо
  stub:
    scheduled-enabled: false           # demo-триггер каждые 30 сек
```

Токен и chat_id можно передать и без правки файла, аргументами запуска:

```
--notification.telegram.bot-token=... --notification.telegram.chat-id=...
```

### 3. Запустите

```bash
mvn spring-boot:run
```

Сервис поднимется на `http://localhost:8080`.

## Как дёрнуть триггер (заглушка) вручную

Это универсальная точка входа — вызывайте её из приложения-источника реальных триггеров, curl-ом или Postman.

### Смена статуса документа

```bash
curl -X POST http://localhost:8080/api/v1/notify -H "Content-Type: application/json" -d "{
  \"clientId\": 2000000030,
  \"eventType\": \"DOC_STATUS_CHANGED\",
  \"recipientPhone\": \"375291112233\",
  \"payload\": {
    \"docNumber\": \"2026136\",
    \"docDate\": \"20.11.2026\",
    \"status\": \"Исполнен\"
  }
}"
```

→ в Telegram придёт: `📄 Документ №2026136 от 20.11.2026 сменил статус на «Исполнен».`

### Изменение баланса

```bash
curl -X POST http://localhost:8080/api/v1/notify -H "Content-Type: application/json" -d "{
  \"clientId\": 2000000030,
  \"eventType\": \"BALANCE_CHANGED\",
  \"payload\": {
    \"account\": \"BY02BPSB30121962750139330010\",
    \"oldBalance\": \"24950.00\",
    \"newBalance\": \"12475.00\",
    \"currency\": \"BYN\"
  }
}"
```

### Документ ожидает подписания

```bash
curl -X POST http://localhost:8080/api/v1/notify -H "Content-Type: application/json" -d "{
  \"clientId\": 2000000030,
  \"eventType\": \"SIGN_REQUIRED\",
  \"payload\": { \"docNumber\": \"2026112\", \"deadline\": \"25.11.2026\" }
}"
```

### Произвольный текст

```bash
curl -X POST http://localhost:8080/api/v1/notify -H "Content-Type: application/json" -d "{
  \"eventType\": \"CUSTOM\",
  \"payload\": { \"text\": \"🔔 Тестовое уведомление\" }
}"
```

Ответ (202 Accepted) содержит отчёт по каждому включённому каналу:

```json
{
  "text": "🔔 Тестовое уведомление",
  "results": [ { "channel": "telegram", "success": true, "error": null } ]
}
```

> ⚠️ **Windows/PowerShell 5.1:** `Invoke-WebRequest` отправляет тело в ANSI-кодировке и портит кириллицу. Для тестов с русским текстом используйте `curl.exe --data-binary "@file.json"` с файлом в UTF-8 (как в скриптах ниже) или PowerShell 7.

Поля запроса:

| Поле | Обязательное | Описание |
|---|---|---|
| `eventType` | да | `DOC_STATUS_CHANGED` / `BALANCE_CHANGED` / `SIGN_REQUIRED` / `CUSTOM` |
| `clientId` | нет | идентификатор клиента (логируется) |
| `recipientChatId` | нет | chat_id Telegram; пусто — берётся из конфига |
| `recipientPhone` | нет | телефон для SMS-канала |
| `payload` | нет | данные события (ключи см. в примерах) |

## Demo-триггер по расписанию

`notification.stub.scheduled-enabled: true` — раз в `interval-ms` (по умолчанию 30 сек) сервис сам отправляет тестовое уведомление. Удобно для демонстрации «уведомления приходят сами».

## Как подставить реальный триггер

Триггеры реализуют интерфейс `hackathon.notification.trigger.TriggerSource`:

```java
public class BankPollingTriggerSource implements TriggerSource {
    @Override
    public void start(Consumer<NotificationRequest> listener) {
        // например: опрашивать GET /api/v1/clients/{id}/documents,
        // ловить смену статуса и звать listener.accept(new NotificationRequest(...))
    }
}
```

Зарегистрируйте класс как `@Component` — REST-эндпоинт, шаблоны и каналы не меняются. Шаблон под новое событие добавляется в `MessageTemplateService` (новый `EventType`).

## Как подключить реальный SMS

`SmsChannel` — заглушка: пишет `[SMS-STUB] to <телефон>: <текст>` в лог. Для реальной отправки напишите класс с интеграцией к провайдеру (интерфейс `NotificationChannel`), пометьте `@Component` — и добавьте/замените бин `SmsChannel`. Включение канала — флаг `notification.sms.enabled`.

## Сборка и тесты

```bash
mvn test          # 22 юнит/веб-теста
mvn package       # jar в target/
java -jar target/notification-service-0.0.1-SNAPSHOT.jar
```

## Структура

```
src/main/java/hackathon/notification/
├── NotificationServiceApplication.java  — точка входа
├── config/NotificationProperties.java    — конфиг (notification.* в yml)
├── controller/NotificationController.java — POST /api/v1/notify (заглушка триггера)
├── dto/                                  — NotificationRequest, EventType, SendResult, NotificationReport
├── service/MessageTemplateService.java   — шаблоны текстов на русском
├── service/NotificationDispatcher.java   — маршрутизация по включённым каналам
├── trigger/TriggerSource.java            — точка расширения для реальных триггеров
├── trigger/ScheduledStubTrigger.java     — demo-триггер по расписанию
└── channel/                               — TelegramChannel (реальный), SmsChannel (заглушка)
```
