import type { ChatMessage, KeyboardButton } from '../api/types'

interface MessageListProps {
  messages: ChatMessage[]
  busy: boolean
  onButton: (button: KeyboardButton, message: ChatMessage) => void
}

function isButtonDisabled(
  button: KeyboardButton,
  message: ChatMessage,
  busy: boolean,
): boolean {
  if (busy) return true
  if (message.keyboardDisabled === true) return true
  if (button.kind === 'callback' && button.id && button.id === message.selectedButtonId) {
    return true
  }
  return false
}

function KeyboardRow({
  row,
  message,
  busy,
  onButton,
}: {
  row: KeyboardButton[]
  message: ChatMessage
  busy: boolean
  onButton: (button: KeyboardButton, message: ChatMessage) => void
}) {
  return (
    <div className="kb" style={{ gridTemplateColumns: `repeat(${row.length}, 1fr)` }}>
      {row.map((button, index) => {
        if (button.kind === 'link') {
          return (
            <a
              key={button.id ?? button.href ?? `link-${index}`}
              className="kb-btn"
              href={button.href}
              target="_blank"
              rel="noreferrer"
            >
              {button.label ?? button.href}
            </a>
          )
        }
        return (
          <button
            key={button.id ?? `${button.kind}-${index}`}
            type="button"
            className="kb-btn"
            disabled={isButtonDisabled(button, message, busy)}
            onClick={() => onButton(button, message)}
          >
            {button.label ?? button.payload ?? ''}
          </button>
        )
      })}
    </div>
  )
}

function AssistantBubble({ message }: { message: ChatMessage }) {
  if (message.card) {
    return (
      <div className="msg-assistant msg-card">
        <div className="msg-card__stripe" />
        <div className="msg-card__body">
          <div className="msg-card__caption">{message.card.title}</div>
          <div className="msg-card__value">{message.card.value}</div>
        </div>
      </div>
    )
  }

  if (!message.text) return null

  return (
    <div className="msg-assistant">
      {message.text}
    </div>
  )
}

export function MessageList({ messages, busy, onButton }: MessageListProps) {
  return (
    <div className="msgs">
      {messages.map((message) => {
        if (message.role === 'USER') {
          return (
            <div key={message.id} className="msg-user">
              {message.text}
            </div>
          )
        }

        const isError = message.status === 'ERROR'
        return (
          <div
            key={message.id}
            className="msg-assistant-wrap"
            data-status={message.status}
          >
            {isError ? (
              <div className="msg-assistant msg-error">{message.text}</div>
            ) : (
              <AssistantBubble message={message} />
            )}
            {message.keyboard && message.keyboard.length > 0 ? (
              <div className="msg-keyboard">
                {message.keyboard.map((row, rowIndex) => (
                  <KeyboardRow
                    key={rowIndex}
                    row={row}
                    message={message}
                    busy={busy}
                    onButton={onButton}
                  />
                ))}
              </div>
            ) : null}
          </div>
        )
      })}
    </div>
  )
}