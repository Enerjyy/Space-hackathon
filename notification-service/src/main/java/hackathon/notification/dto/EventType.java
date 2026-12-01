package hackathon.notification.dto;

public enum EventType {
    /** Смена статуса платёжного документа (Исполнен / Отклонён и т.п.) */
    DOC_STATUS_CHANGED,
    /** Изменение баланса счёта */
    BALANCE_CHANGED,
    /** Документ ожидает подписания/согласования */
    SIGN_REQUIRED,
    /** Произвольный текст уведомления (payload["text"]) */
    CUSTOM
}
