/**
 * notification-client.js — универсальный клиент сервиса уведомлений.
 *
 * Работает и в браузере, и в Node.js 18+ (где есть глобальный fetch).
 * Бэкенду PWA достаточно `import` этого модуля и одного вызова.
 *
 * Примеры — в README-INTEGRATION.md рядом с этим файлом.
 */

/** Адрес сервиса уведомлений (поменяйте при деплое на другой хост). */
export const NOTIFICATION_SERVICE_URL = "http://localhost:8080";

/**
 * Главная функция: отправляет уведомление и возвращает отчёт сервиса.
 *
 * @param {Object} params
 * @param {string} params.eventType   DOC_STATUS_CHANGED | BALANCE_CHANGED | SIGN_REQUIRED | CUSTOM
 * @param {Object} [params.payload]   данные события (ключи зависят от типа)
 * @param {number} [params.clientId] идентификатор клиента (логируется)
 * @param {string} [params.recipientChatId] chat_id Telegram (по умолчанию — из конфига сервиса)
 * @param {string} [params.recipientPhone]  телефон для SMS-канала
 * @param {string} [params.baseUrl] адрес сервиса (по умолчанию NOTIFICATION_SERVICE_URL)
 * @returns {Promise<{text: string, results: Array<{channel: string, success: boolean, error: ?string}>}>}
 *   текст сообщения и результат доставки по каждому включённому каналу
 * @throws {Error} если сервис недоступен или вернул ошибку (4xx/5xx)
 */
export async function sendNotification({
  eventType,
  payload = {},
  clientId,
  recipientChatId,
  recipientPhone,
  baseUrl = NOTIFICATION_SERVICE_URL,
}) {
  const body = { eventType, payload };
  if (clientId !== undefined) body.clientId = clientId;
  if (recipientChatId !== undefined) body.recipientChatId = recipientChatId;
  if (recipientPhone !== undefined) body.recipientPhone = recipientPhone;

  let response;
  try {
    response = await fetch(`${baseUrl}/api/v1/notify`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(body),
    });
  } catch (e) {
    throw new Error(`Сервис уведомлений недоступен (${baseUrl}): ${e.message}`);
  }
  if (!response.ok && response.status !== 202) {
    throw new Error(`Сервис уведомлений вернул HTTP ${response.status}`);
  }
  return response.json();
}

/** Смена статуса документа: «Документ №N от D сменил статус на «S».» */
export function notifyDocStatusChanged(
  { docNumber, docDate, status, ...rest },
) {
  return sendNotification({
    eventType: "DOC_STATUS_CHANGED",
    payload: { docNumber, docDate, status },
    ...rest,
  });
}

/** Изменение баланса: «Счёт A: баланс O → N CUR.» */
export function notifyBalanceChanged(
  { account, oldBalance, newBalance, currency, ...rest },
) {
  return sendNotification({
    eventType: "BALANCE_CHANGED",
    payload: { account, oldBalance, newBalance, currency },
    ...rest,
  });
}

/** Документ ожидает подписания: «Документ №N ожидает подписания до D.» */
export function notifySignRequired(
  { docNumber, deadline, ...rest },
) {
  return sendNotification({
    eventType: "SIGN_REQUIRED",
    payload: { docNumber, deadline },
    ...rest,
  });
}

/** Произвольный текст уведомления. */
export function notifyCustom(text, rest = {}) {
  return sendNotification({ eventType: "CUSTOM", payload: { text }, ...rest });
}

/**
 * Ссылка онбординга «Включить уведомления в Telegram» для пользователя PWA.
 *
 * Покажите кнопку с этой ссылкой; после клика Telegram откроет чат с ботом,
 * сервис запомнит связку userId → chat_id и будет слать уведомления
 * этому пользователю автоматически (в sendNotification передавайте clientId=userId).
 *
 * @param {number|string} userId идентификатор пользователя в вашем приложении
 * @returns {Promise<string>} ссылка вида https://t.me/<бот>?start=<userId>
 * @throws {Error} если бот не настроен (notification.telegram.bot-username)
 */
export async function getTelegramOnboardingLink(userId, baseUrl = NOTIFICATION_SERVICE_URL) {
  const resp = await fetch(
    `${baseUrl}/api/v1/telegram/link?userId=${encodeURIComponent(userId)}`,
  );
  const data = await resp.json().catch(() => ({}));
  if (!resp.ok) {
    throw new Error(data.message || `Сервис уведомлений вернул HTTP ${resp.status}`);
  }
  return data.link;
}
