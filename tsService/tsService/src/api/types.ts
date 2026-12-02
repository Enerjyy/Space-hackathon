// Shared chat API types. Mirrors the backend MessageDto / ConversationDto
// contracts (bankService). See docs/superpowers/plans/2026-12-02-ts-chat-whisper.md.

export type Role = 'USER' | 'ASSISTANT'

export interface InfoCard {
  title: string
  value: string
  caption?: string
}

export interface KeyboardButton {
  /** Required for callback buttons. */
  id?: string
  /** Required for reply buttons. */
  label?: string
  kind: 'reply' | 'callback' | 'link'
  /** Callback payload (callback buttons). */
  payload?: string
  /** Link target (link buttons). */
  href?: string
}

export interface ChatMessage {
  id: string
  conversationId: string
  role: Role
  text: string | null
  card: InfoCard | null
  /** Rows of buttons. */
  keyboard: KeyboardButton[][] | null
  keyboardDisabled: boolean | null
  /** Id of an already-pressed callback button. */
  selectedButtonId: string | null
  /** STREAMING | DONE | ERROR */
  status: string
  /** ISO instant. */
  createdAt: string
}

export interface Conversation {
  id: string
  title: string | null
  createdAt?: string
  updatedAt?: string
  lastMessageAt?: string
  messageCount?: number
}

export interface StartEvent {
  conversationId: string
  assistantMessageId: string
  userMessage: ChatMessage
}

export interface DeltaEvent {
  messageId: string
  text: string
}

export interface CardEvent {
  messageId: string
  card: InfoCard
}

export interface KeyboardEvent {
  messageId: string
  keyboard: KeyboardButton[][]
}

export interface DoneEvent {
  messageId: string
  status: string
  createdAt: string
}

export interface ErrorEvent {
  code: string
  message: string
  retryable: boolean
}

export type SseEvent =
  | StartEvent
  | DeltaEvent
  | CardEvent
  | KeyboardEvent
  | DoneEvent
  | ErrorEvent