# Notification Service Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Spring Boot сервис уведомлений для хакатонного банковского API: по триггеру (REST-заглушка или запланированное демо-событие) отправляет сообщения в Telegram (реально) и SMS (заглушка в лог), с лёгкой заменой источника триггера и каналов.

**Architecture:** `TriggerSource` (инт.) → `NotificationDispatcher` → `NotificationChannel` (инт.: Telegram реальный, SMS-заглушка). REST-эндпоинт `POST /api/v1/notify` — универсальная ручная заглушка триггера. `@Scheduled` демо-триггер опционально включается конфигом.

**Tech Stack:** Java 17, Spring Boot 3.2+ (web, validation), Maven, JUnit 5 + MockMvc + OkHttp MockWebServer (test).

**Spec:** `docs/2026-12-01-notification-service-design.md` (дизайн согласован с владельцем 2026-12-01; триггер — универсальная заглушка, Telegram реальный, SMS — заглушка с возможностью подключения позже).

## Global Constraints

- Java 17, Spring Boot 3.2.x, Maven.
- Токен бота и chat_id только в `application.yml`, никогда в коде.
- Вкл/выкл каждого канала — флаг в конфиге (`notification.telegram.enabled`, `notification.sms.enabled`).
- Приложение обязано стартовать без настроенного токена: TelegramChannel возвращает `SendResult(false, "token not configured")`, не падая.
- Все тексты сообщений — на русском.
- Ничего не менять в существующих файлах хакатона; проект целиком в `notification-service/`.

## Review Focus

1. **Отсутствующие поля в payload события** (например, DOC_STATUS_CHANGED без docNumber) → шаблон подставляет «—», не падает. Тест: Task 2.
2. **Все каналы отключены** → запрос обрабатывается, отчёт с пустым списком результатов, не ошибка. Тест: Task 5.
3. **Telegram API недоступен / отвечает ошибкой** → `SendResult(false, ...)`, остальные каналы работают, сервис жив. Тест: Task 4.
4. **Невалидное тело запроса** (нет eventType, битый JSON) → 400 с понятным сообщением. Тест: Task 5.
5. **Канал включён, но токен не задан** → `SendResult(false, "telegram token not configured")`. Тест: Task 4.

---

### Task 1: Каркас проекта

**Files:**
- Create: `pom.xml`, `src/main/java/hackathon/notification/NotificationServiceApplication.java`, `src/main/resources/application.yml`, `src/test/java/hackathon/notification/ContextLoadsTest.java`
- Create: `.gitignore`

**Interfaces:**
- Produces: runnable Spring Boot app; groupId `hackathon`, artifactId `notification-service`.

- [ ] **Step 1: Создать pom.xml** — spring-boot-starter-web, spring-boot-starter-validation; test: spring-boot-starter-test, `com.squareup.okhttp3:mockwebserver`.
- [ ] **Step 2: Создать класс приложения и application.yml** с секцией `notification` (telegram/sms/stub из дизайна, пустые token/chat-id по умолчанию, `stub.scheduled-enabled: false`).
- [ ] **Step 3: Test** — `ContextLoadsTest`: `@SpringBootTest`, контекст загружается.
- [ ] **Step 4: Run** `mvn test` — PASS.
- [ ] **Step 5: `git init`, commit "chore: scaffold Spring Boot app".**

### Task 2: DTO и шаблоны сообщений

**Files:**
- Create: `src/main/java/hackathon/notification/dto/EventType.java`, `NotificationRequest.java`, `NotificationReport.java`, `SendResult.java`
- Create: `src/main/java/hackathon/notification/service/MessageTemplateService.java`
- Test: `src/test/java/hackathon/notification/service/MessageTemplateServiceTest.java`

**Interfaces:**
- `enum EventType { DOC_STATUS_CHANGED, BALANCE_CHANGED, SIGN_REQUIRED, CUSTOM }`
- `record NotificationRequest(Long clientId, EventType eventType, String recipientChatId, String recipientPhone, Map<String,String> payload)`
- `record SendResult(String channel, boolean success, String error)`
- `record NotificationReport(String text, List<SendResult> results)`
- Produces: `String MessageTemplateService.render(NotificationRequest)` — русский текст по типу события; отсутствующие поля → «—».

- [ ] **Step 1: Написать failing-тесты**: рендер всех 4 типов событий с полным payload (точные ожидаемые строки), + DOC_STATUS_CHANGED с пустым payload (подстановка «—»), + CUSTOM с ключом `text`.
- [ ] **Step 2: Run** `mvn test -Dtest=MessageTemplateServiceTest` — FAIL (класса нет).
- [ ] **Step 3: Реализовать DTO и MessageTemplateService** (обычная строковая сборка, без шаблонизаторов).
- [ ] **Step 4: Run** — PASS.
- [ ] **Step 5: Commit "feat: notification DTOs and message templates".**

### Task 3: Интерфейс канала, конфигурация, SMS-заглушка

**Files:**
- Create: `src/main/java/hackathon/notification/channel/NotificationChannel.java`, `SmsChannel.java`
- Create: `src/main/java/hackathon/notification/config/NotificationProperties.java` (пакет `hackathon.notification.config`)
- Test: `src/test/java/hackathon/notification/channel/SmsChannelTest.java`

**Interfaces:**
- `interface NotificationChannel { String name(); SendResult send(String text, NotificationRequest request); }`
- `@ConfigurationProperties("notification") NotificationProperties`: `Telegram{enabled,botToken,chatId,apiUrl="https://api.telegram.org"}`, `Sms{enabled}`, `Stub{scheduledEnabled,intervalMs=30000}`; геттеры + `@EnableConfigurationProperties` на классе приложения.
- Produces: `SmsChannel` — заглушка: пишет в slf4j-лог `[SMS-STUB] to {phone}: {text}`, возвращает `SendResult("sms-stub", true, null)`; phone из запроса или «(не указан)».

- [ ] **Step 1: Failing-тест**: send возвращает success с channel="sms-stub"; name()="sms-stub".
- [ ] **Step 2: Run** — FAIL.
- [ ] **Step 3: Реализовать** NotificationChannel, NotificationProperties, SmsChannel (`@ConditionalOnProperty` не использовать — фильтр по enabled в диспетчере, чтобы проще тестировать).
- [ ] **Step 4: Run** — PASS (весь `mvn test`).
- [ ] **Step 5: Commit "feat: channel interface, properties, SMS stub channel".**

### Task 4: TelegramChannel — реальная отправка

**Files:**
- Create: `src/main/java/hackathon/notification/channel/TelegramChannel.java`
- Test: `src/test/java/hackathon/notification/channel/TelegramChannelTest.java`

**Interfaces:**
- Consumes: `NotificationChannel`, `SendResult`, `NotificationProperties` (из Task 3).
- Produces: `TelegramChannel implements NotificationChannel`; `name()="telegram"`; POST `{apiUrl}/bot{token}/sendMessage` с JSON `{"chat_id": <chatId из запроса или конфига>, "text": <text>}`; 200 → `SendResult("telegram", true, null)`; не-200/исключение/пустой токен → `SendResult("telegram", false, <причина>)`, исключения наружу не пробрасывает.

- [ ] **Step 1: Failing-тесты** (MockWebServer): (а) успешная отправка — проверка пути `/bot<token>/sendMessage`, тела JSON (chat_id, text); (б) ответ 500 → failure-result; (в) пустой botToken → failure "telegram token not configured" без сетевого вызова.
- [ ] **Step 2: Run** — FAIL.
- [ ] **Step 3: Реализовать** через `RestClient` (Jackson для тела).
- [ ] **Step 4: Run** — PASS.
- [ ] **Step 5: Commit "feat: real Telegram channel via Bot API".**

### Task 5: NotificationDispatcher и REST-контроллер

**Files:**
- Create: `src/main/java/hackathon/notification/service/NotificationDispatcher.java`, `src/main/java/hackathon/notification/controller/NotificationController.java`
- Test: `src/test/java/hackathon/notification/service/NotificationDispatcherTest.java`, `src/test/java/hackathon/notification/controller/NotificationControllerTest.java`

**Interfaces:**
- Consumes: `MessageTemplateService.render`, `NotificationChannel` из Tasks 2–4.
- Produces: `NotificationDispatcher.notify(NotificationRequest) → NotificationReport` — рендер текста, отправка только в каналы с `enabled=true` (инъекция списка каналов + properties), сбор результатов.
- Produces: `NotificationController`: `POST /api/v1/notify` → 202 + NotificationReport; валидация: eventType обязателен (`@NotNull`), иначе 400.

- [ ] **Step 1: Failing-тесты диспетчера**: два fake-канала (enabled/disabled) → текст уходит только в enabled; все disabled → отчёт с пустыми results.
- [ ] **Step 2: Failing-тесты контроллера** (MockMvc + fake channel): валидный запрос → 202, в ответе текст и результат; отсутствие eventType → 400.
- [ ] **Step 3: Run** — FAIL.
- [ ] **Step 4: Реализовать** диспетчер и контроллер; `@Valid @RequestBody`.
- [ ] **Step 5: Run** — PASS (`mvn test`).
- [ ] **Step 6: Commit "feat: dispatcher and notify REST endpoint".**

### Task 6: Демо-триггер по расписанию, README, сквозная проверка

**Files:**
- Create: `src/main/java/hackathon/notification/trigger/TriggerSource.java`, `ScheduledStubTrigger.java`
- Create: `README.md`

**Interfaces:**
- `interface TriggerSource { void start(Consumer<NotificationRequest> listener); }`
- `ScheduledStubTrigger implements TriggerSource`: если `stub.scheduledEnabled` — `@Scheduled(fixedDelayString = "${notification.stub.interval-ms}")` шлёт в listener `NotificationRequest` с `EventType.CUSTOM` и payload `text="🔔 Тестовое уведомление (заглушка триггера), время {HH:mm:ss}"`.

- [ ] **Step 1: Реализовать TriggerSource + ScheduledStubTrigger** (тест опционален: проверка формирования payload); `@EnableScheduling`.
- [ ] **Step 2: Run** `mvn test` — PASS.
- [ ] **Step 3: README.md**: как создать бота (@BotFather), как узнать chat_id (@userinfobot), куда вставить token/chat_id, запуск `mvn spring-boot:run`, пример curl для всех типов событий, как включить scheduled-заглушку, как потом подключить реальный триггер (новый класс `TriggerSource`/`NotificationChannel`).
- [ ] **Step 4: Сквозная проверка**: `mvn package`, `java -jar target/notification-service-*.jar`, `curl POST /api/v1/notify` → 202 + отчёт (telegram с пустым токеном → failure-result как задизайнено; sms включить → success).
- [ ] **Step 5: Commit "feat: scheduled stub trigger, README, e2e verification".**
