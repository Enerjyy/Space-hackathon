interface ComposerProps {
  value: string
  onChange: (value: string) => void
  onSend: () => void
  onToggleMic: () => void
  micVisible: boolean
  recording: boolean
  recordSeconds: number
  error: string | null
  hint: string | null
  disabled: boolean
}

export function Composer({
  value,
  onChange,
  onSend,
  onToggleMic,
  micVisible,
  recording,
  recordSeconds,
  error,
  hint,
  disabled,
}: ComposerProps) {
  return (
    <div className="composer">
      <div className="composer__row">
        <label className="sr-only" htmlFor="msg">
          Сообщение ассистенту
        </label>
        <div className="composer__pill">
          <input
            id="msg"
            type="text"
            placeholder="Напишите сообщение…"
            value={value}
            disabled={disabled}
            onChange={(event) => onChange(event.target.value)}
            onKeyDown={(event) => {
              if (event.key === 'Enter') {
                event.preventDefault()
                onSend()
              }
            }}
          />
          <button
            type="button"
            aria-label="Отправить"
            className="composer__send"
            onClick={onSend}
            disabled={disabled}
          >
            <svg
              width="20"
              height="20"
              viewBox="0 0 24 24"
              fill="none"
              stroke="#fff"
              strokeWidth="2.2"
              strokeLinecap="round"
              strokeLinejoin="round"
              aria-hidden="true"
            >
              <path d="M12 19V5M5 12l7-7 7 7" />
            </svg>
          </button>
        </div>

        {micVisible ? (
          <button
            type="button"
            aria-label={recording ? 'Остановить запись' : 'Голосовой ввод'}
            className={`mic-btn${recording ? ' mic-btn--recording' : ''}`}
            onClick={onToggleMic}
          >
            {recording ? (
              <span className="mic-btn__timer">{recordSeconds}с</span>
            ) : (
              <svg
                width="24"
                height="24"
                viewBox="0 0 24 24"
                fill="none"
                stroke="#fff"
                strokeWidth="2"
                strokeLinecap="round"
                strokeLinejoin="round"
                aria-hidden="true"
              >
                <rect x="9" y="3" width="6" height="12" rx="3" />
                <path d="M5 11a7 7 0 0 0 14 0M12 18v3" />
              </svg>
            )}
          </button>
        ) : null}
      </div>

      {error ? <div className="composer__error">{error}</div> : null}
      {hint ? <div className="composer__hint">{hint}</div> : null}
    </div>
  )
}