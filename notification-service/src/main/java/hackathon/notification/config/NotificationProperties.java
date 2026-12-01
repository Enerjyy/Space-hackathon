package hackathon.notification.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Конфигурация сервиса уведомлений (секция notification в application.yml).
 */
@ConfigurationProperties(prefix = "notification")
public class NotificationProperties {

    private final Telegram telegram = new Telegram();
    private final Sms sms = new Sms();
    private final Stub stub = new Stub();
    private final Cors cors = new Cors();

    public Telegram getTelegram() {
        return telegram;
    }

    public Sms getSms() {
        return sms;
    }

    public Stub getStub() {
        return stub;
    }

    public Cors getCors() {
        return cors;
    }

    /** Настройки реального Telegram-канала. */
    public static class Telegram {
        /** Включён ли канал. */
        private boolean enabled = true;
        /** Токен бота от @BotFather. */
        private String botToken = "";
        /** chat_id по умолчанию, если не указан в запросе. */
        private String chatId = "";
        /** Базовый URL Telegram Bot API. */
        private String apiUrl = "https://api.telegram.org";
        /** Таймаут подключения, мс. */
        private long connectTimeoutMs = 5000;
        /** Таймаут чтения ответа, мс. */
        private long responseTimeoutMs = 10000;
        /** Username бота (без @) — для построения ссылки онбординга t.me/<бот>?start=<userId>. */
        private String botUsername = "";
        /** Опрашивать ли getUpdates для ловли /start (глубокие ссылки). */
        private boolean pollingEnabled = true;
        /** Интервал опроса getUpdates, мс. */
        private long pollingIntervalMs = 3000;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getBotToken() {
            return botToken;
        }

        public void setBotToken(String botToken) {
            this.botToken = botToken;
        }

        public String getChatId() {
            return chatId;
        }

        public void setChatId(String chatId) {
            this.chatId = chatId;
        }

        public String getApiUrl() {
            return apiUrl;
        }

        public void setApiUrl(String apiUrl) {
            this.apiUrl = apiUrl;
        }

        public long getConnectTimeoutMs() {
            return connectTimeoutMs;
        }

        public void setConnectTimeoutMs(long connectTimeoutMs) {
            this.connectTimeoutMs = connectTimeoutMs;
        }

        public long getResponseTimeoutMs() {
            return responseTimeoutMs;
        }

        public void setResponseTimeoutMs(long responseTimeoutMs) {
            this.responseTimeoutMs = responseTimeoutMs;
        }

        public String getBotUsername() {
            return botUsername;
        }

        public void setBotUsername(String botUsername) {
            this.botUsername = botUsername;
        }

        public boolean isPollingEnabled() {
            return pollingEnabled;
        }

        public void setPollingEnabled(boolean pollingEnabled) {
            this.pollingEnabled = pollingEnabled;
        }

        public long getPollingIntervalMs() {
            return pollingIntervalMs;
        }

        public void setPollingIntervalMs(long pollingIntervalMs) {
            this.pollingIntervalMs = pollingIntervalMs;
        }
    }

    /** Настройки SMS-заглушки. */
    public static class Sms {
        /** Включена ли SMS-заглушка (пишет текст в лог). */
        private boolean enabled = false;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }

    /** Настройки триггера-заглушки по расписанию. */
    public static class Stub {
        /** Отправлять ли demo-уведомление по расписанию. */
        private boolean scheduledEnabled = false;
        /** Интервал demo-триггера, мс. */
        private long intervalMs = 30000;

        public boolean isScheduledEnabled() {
            return scheduledEnabled;
        }

        public void setScheduledEnabled(boolean scheduledEnabled) {
            this.scheduledEnabled = scheduledEnabled;
        }

        public long getIntervalMs() {
            return intervalMs;
        }

        public void setIntervalMs(long intervalMs) {
            this.intervalMs = intervalMs;
        }
    }

    /** CORS: разрешённые origin для браузерных вызовов /api/v1/notify. */
    public static class Cors {
        /**
         * Разрешённые origin ("*" — любой; для продакшена перечислите конкретные,
         * например https://app.example.com).
         */
        private java.util.List<String> allowedOrigins = java.util.List.of("*");

        public java.util.List<String> getAllowedOrigins() {
            return allowedOrigins;
        }

        public void setAllowedOrigins(java.util.List<String> allowedOrigins) {
            this.allowedOrigins = allowedOrigins;
        }
    }
}
