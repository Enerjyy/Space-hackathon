// Typed chat API client. Talks to the existing bankService endpoints:
//   POST /api/chat/conversations
//   GET  /api/chat/conversations
//   GET  /api/chat/conversations/{id}/messages
//   POST /api/chat/messages            (SSE)
//   POST /api/chat/messages/callback   (SSE)
//
// All requests carry the demo user header. See the plan for the exact contract.

import { parseSseStream } from './sse'
import type {
  ChatMessage,
  Conversation,
  DeltaEvent,
  DoneEvent,
  ErrorEvent,
  InfoCard,
  KeyboardButton,
  KeyboardEvent,
  CardEvent,
  StartEvent,
} from './types'

export const USER_ID = 'demo-user'

export class ApiError extends Error {
  status: number
  code?: string

  constructor(status: number, message?: string, code?: string) {
    super(message ?? `HTTP ${status}`)
    this.name = 'ApiError'
    this.status = status
    this.code = code
  }
}

function baseHeaders(extra?: Record<string, string>): Record<string, string> {
  return { 'X-User-Id': USER_ID, ...extra }
}

async function toApiError(res: Response): Promise<ApiError> {
  let code: string | undefined
  let message: string | undefined
  try {
    const body = (await res.json()) as { code?: string; message?: string }
    code = body?.code
    message = body?.message
  } catch {
    // Non-JSON error body — keep the status only.
  }
  return new ApiError(res.status, message, code)
}

export async function createConversation(title?: string): Promise<Conversation> {
  const res = await fetch('/api/chat/conversations', {
    method: 'POST',
    headers: baseHeaders({ 'Content-Type': 'application/json' }),
    body: JSON.stringify(title ? { title } : {}),
  })
  if (!res.ok) throw await toApiError(res)
  return (await res.json()) as Conversation
}

export async function listConversations(limit = 20): Promise<Conversation[]> {
  const res = await fetch(`/api/chat/conversations?limit=${limit}`, {
    headers: baseHeaders(),
  })
  if (!res.ok) throw await toApiError(res)
  return (await res.json()) as Conversation[]
}

export async function getMessages(
  conversationId: string,
  limit = 50,
): Promise<ChatMessage[]> {
  const res = await fetch(
    `/api/chat/conversations/${conversationId}/messages?limit=${limit}`,
    { headers: baseHeaders() },
  )
  if (!res.ok) throw await toApiError(res)
  return (await res.json()) as ChatMessage[]
}

export interface StreamHandlers {
  onStart?: (event: StartEvent) => void
  onDelta?: (messageId: string, text: string) => void
  onCard?: (messageId: string, card: InfoCard) => void
  onKeyboard?: (messageId: string, keyboard: KeyboardButton[][]) => void
  onDone?: (messageId: string) => void
  onError?: (event: ErrorEvent) => void
}

async function consumeStream(
  res: Response,
  handlers: StreamHandlers,
): Promise<void> {
  if (res.body === null) return

  for await (const message of parseSseStream(res.body)) {
    let event: unknown
    try {
      event = JSON.parse(message.data)
    } catch {
      continue // Ignore malformed frames rather than tearing down the stream.
    }

    switch (message.event) {
      case 'start': {
        const e = event as StartEvent
        handlers.onStart?.(e)
        break
      }
      case 'delta': {
        const e = event as DeltaEvent
        handlers.onDelta?.(e.messageId, e.text)
        break
      }
      case 'card': {
        const e = event as CardEvent
        handlers.onCard?.(e.messageId, e.card)
        break
      }
      case 'keyboard': {
        const e = event as KeyboardEvent
        handlers.onKeyboard?.(e.messageId, e.keyboard)
        break
      }
      case 'done': {
        const e = event as DoneEvent
        handlers.onDone?.(e.messageId)
        return
      }
      case 'error': {
        const e = event as ErrorEvent
        handlers.onError?.(e)
        return
      }
      default:
        // Unknown event names are silently ignored.
        break
    }
  }
}

export async function sendMessage(
  conversationId: string,
  text: string,
  handlers: StreamHandlers,
  signal?: AbortSignal,
): Promise<void> {
  const trimmed = text.trim()
  if (trimmed.length === 0 || trimmed.length > 2000) {
    throw new ApiError(
      400,
      'Сообщение должно содержать от 1 до 2000 символов',
      'VALIDATION_ERROR',
    )
  }

  const res = await fetch('/api/chat/messages', {
    method: 'POST',
    headers: baseHeaders({
      'Content-Type': 'application/json',
      Accept: 'text/event-stream',
    }),
    body: JSON.stringify({ conversationId, text: trimmed }),
    signal,
  })
  if (!res.ok) throw await toApiError(res)
  await consumeStream(res, handlers)
}

export async function sendCallback(
  conversationId: string,
  callback: string,
  messageId?: string,
  buttonId?: string,
  handlers?: StreamHandlers,
): Promise<void> {
  const res = await fetch('/api/chat/messages/callback', {
    method: 'POST',
    headers: baseHeaders({
      'Content-Type': 'application/json',
      Accept: 'text/event-stream',
    }),
    body: JSON.stringify({ conversationId, callback, messageId, buttonId }),
  })

  if (res.status === 409) {
    throw new ApiError(409, 'Эта кнопка уже нажата', 'BUTTON_ALREADY_PRESSED')
  }
  if (!res.ok) throw await toApiError(res)
  if (handlers) await consumeStream(res, handlers)
}