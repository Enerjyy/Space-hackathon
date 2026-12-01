import { useEffect, useRef, useState } from 'react'
import {
  ApiError,
  createConversation,
  getMessages,
  listConversations,
  sendCallback,
  sendMessage,
} from './api/chat'
import type { StreamHandlers } from './api/chat'
import type { ChatMessage, KeyboardButton, StartEvent } from './api/types'
import { isVoiceSupported, transcribe, VoiceRecorder } from './api/voice'
import { Composer } from './components/Composer'
import { Header } from './components/Header'
import { MessageList } from './components/MessageList'
import './App.css'

function assistantPlaceholder(event: StartEvent): ChatMessage {
  return {
    id: event.assistantMessageId,
    conversationId: event.conversationId,
    role: 'ASSISTANT',
    text: '',
    card: null,
    keyboard: null,
    keyboardDisabled: null,
    selectedButtonId: null,
    status: 'STREAMING',
    createdAt: new Date().toISOString(),
  }
}

export default function App() {
  const [conversationId, setConversationId] = useState<string | null>(null)
  const [messages, setMessages] = useState<ChatMessage[]>([])
  const [input, setInput] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [hint, setHint] = useState<string | null>(null)

  const [recording, setRecording] = useState(false)
  const [recordSeconds, setRecordSeconds] = useState(0)
  const recorderRef = useRef<VoiceRecorder | null>(null)
  const errorIdRef = useRef(0)

  const scrollRef = useRef<HTMLDivElement | null>(null)
  const nearBottomRef = useRef(true)
  const initializedRef = useRef(false)

  // Initial load: resume the most recent conversation, or create a fresh one.
  useEffect(() => {
    if (initializedRef.current) return
    initializedRef.current = true

    void (async () => {
      try {
        const conversations = await listConversations(1)
        if (conversations.length > 0) {
          const conversation = conversations[0]
          setConversationId(conversation.id)
          const history = await getMessages(conversation.id, 50)
          setMessages(history)
        } else {
          const conversation = await createConversation()
          setConversationId(conversation.id)
        }
      } catch {
        setError('Не удалось загрузить диалог')
      }
    })()
  }, [])

  // Keep the view pinned to the bottom while the user is already there.
  useEffect(() => {
    const node = scrollRef.current
    if (node && nearBottomRef.current) {
      node.scrollTop = node.scrollHeight
    }
  }, [messages])

  // Recording timer.
  useEffect(() => {
    if (!recording) return
    const id = setInterval(() => setRecordSeconds((s) => s + 1), 1000)
    return () => clearInterval(id)
  }, [recording])

  // Release the microphone on unmount.
  useEffect(() => {
    return () => {
      void recorderRef.current?.stop().catch(() => undefined)
    }
  }, [])

  function pushError(text: string) {
    errorIdRef.current += 1
    const bubble: ChatMessage = {
      id: `error-${errorIdRef.current}`,
      conversationId: conversationId ?? '',
      role: 'ASSISTANT',
      text,
      card: null,
      keyboard: null,
      keyboardDisabled: null,
      selectedButtonId: null,
      status: 'ERROR',
      createdAt: new Date().toISOString(),
    }
    setMessages((prev) => [...prev, bubble])
  }

  function buildHandlers(): StreamHandlers {
    return {
      onStart: (event) => {
        setMessages((prev) => {
          const hasPendingUser = prev.some((m) => m.id.startsWith('temp-'))
          const base = hasPendingUser
            ? prev.map((m) => (m.id.startsWith('temp-') ? event.userMessage : m))
            : [...prev, event.userMessage]
          return [...base, assistantPlaceholder(event)]
        })
      },
      onDelta: (messageId, text) => {
        setMessages((prev) =>
          prev.map((m) =>
            m.id === messageId ? { ...m, text: (m.text ?? '') + text } : m,
          ),
        )
      },
      onCard: (messageId, card) => {
        setMessages((prev) =>
          prev.map((m) => (m.id === messageId ? { ...m, card } : m)),
        )
      },
      onKeyboard: (messageId, keyboard) => {
        setMessages((prev) =>
          prev.map((m) => (m.id === messageId ? { ...m, keyboard } : m)),
        )
      },
      onDone: (messageId) => {
        setMessages((prev) =>
          prev.map((m) => (m.id === messageId ? { ...m, status: 'DONE' } : m)),
        )
      },
      onError: (event) => pushError(event.message),
    }
  }

  async function handleSend(text: string) {
    const trimmed = text.trim()
    if (trimmed.length === 0) {
      setError('Введите сообщение')
      return
    }
    if (trimmed.length > 2000) {
      setError('Сообщение не должно превышать 2000 символов')
      return
    }
    if (!conversationId || busy) return

    setError(null)
    setHint(null)
    setBusy(true)
    setInput('')

    const tempId = `temp-${Date.now()}`
    const optimistic: ChatMessage = {
      id: tempId,
      conversationId,
      role: 'USER',
      text: trimmed,
      card: null,
      keyboard: null,
      keyboardDisabled: null,
      selectedButtonId: null,
      status: 'DONE',
      createdAt: new Date().toISOString(),
    }
    setMessages((prev) => [...prev, optimistic])

    try {
      await sendMessage(conversationId, trimmed, buildHandlers())
    } catch (e) {
      const message =
        e instanceof ApiError ? e.message : 'Не удалось отправить сообщение'
      pushError(message)
    } finally {
      setBusy(false)
    }
  }

  async function handleButton(button: KeyboardButton, message: ChatMessage) {
    if (button.kind === 'link') return
    if (button.kind === 'reply') {
      await handleSend(button.label ?? '')
      return
    }
    if (!conversationId || busy) return
    if (message.keyboardDisabled === true) return
    if (button.id && button.id === message.selectedButtonId) return

    setError(null)
    setHint(null)
    setBusy(true)
    // Disable the pressed button locally right away.
    setMessages((prev) =>
      prev.map((m) =>
        m.id === message.id
          ? { ...m, selectedButtonId: button.id ?? m.selectedButtonId }
          : m,
      ),
    )

    try {
      await sendCallback(
        conversationId,
        button.payload ?? '',
        message.id,
        button.id,
        buildHandlers(),
      )
    } catch (e) {
      if (e instanceof ApiError && e.status === 409) {
        pushError('Эта кнопка уже нажата')
      } else {
        const text =
          e instanceof ApiError ? e.message : 'Не удалось обработать нажатие'
        pushError(text)
      }
    } finally {
      setBusy(false)
    }
  }

  async function handleToggleMic() {
    if (recording) {
      const recorder = recorderRef.current
      setRecording(false)
      recorderRef.current = null
      if (!recorder) return
      try {
        const blob = await recorder.stop()
        const result = await transcribe(blob)
        if (result.text.trim().length > 0) {
          setInput(result.text)
          setHint(null)
        } else {
          setHint('Не расслышал…')
        }
      } catch {
        setError('Не удалось распознать речь')
      }
      return
    }

    try {
      const recorder = new VoiceRecorder()
      recorderRef.current = recorder
      await recorder.start()
      setError(null)
      setHint(null)
      setRecordSeconds(0)
      setRecording(true)
    } catch {
      recorderRef.current = null
      setError('Нет доступа к микрофону')
    }
  }

  return (
    <div className="chat-frame">
      <Header />
      <div
        className="msgs-scroll"
        ref={scrollRef}
        onScroll={() => {
          const node = scrollRef.current
          if (!node) return
          nearBottomRef.current =
            node.scrollHeight - node.scrollTop - node.clientHeight < 80
        }}
      >
        <MessageList messages={messages} busy={busy} onButton={handleButton} />
      </div>
      <Composer
        value={input}
        onChange={(value) => {
          setInput(value)
          if (hint) setHint(null)
          if (error) setError(null)
        }}
        onSend={() => void handleSend(input)}
        onToggleMic={() => void handleToggleMic()}
        micVisible={isVoiceSupported()}
        recording={recording}
        recordSeconds={recordSeconds}
        error={error}
        hint={hint}
        disabled={busy}
      />
    </div>
  )
}