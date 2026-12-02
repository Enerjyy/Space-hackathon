// Demo runner: replays every phrase from demoInputs.ts against a live stack and
// prints the assistant's answer, inline keyboard and info card for each input.
//
//   BASE_URL=http://localhost:90 npm run demo:inputs

import { demoInputs } from '../src/dev/demoInputs'

const BASE_URL = process.env.BASE_URL ?? 'http://localhost:90'
const USER_ID = 'demo-user'

interface SseMessage {
  event: string
  data: string
}

function parseEvent(raw: string): SseMessage | null {
  let event = ''
  const data: string[] = []

  for (const line of raw.split(/\r?\n/)) {
    if (line === '' || line.startsWith(':')) continue
    const colon = line.indexOf(':')
    const field = colon === -1 ? line : line.slice(0, colon)
    let value = colon === -1 ? '' : line.slice(colon + 1)
    if (value.startsWith(' ')) value = value.slice(1)
    if (field === 'event') event = value.trim()
    else if (field === 'data') data.push(value)
  }

  if (data.length === 0) return null
  return { event: event === '' ? 'message' : event, data: data.join('\n') }
}

async function* parseSse(
  body: ReadableStream<Uint8Array>,
): AsyncGenerator<SseMessage> {
  const reader = body.getReader()
  const decoder = new TextDecoder()
  let buffer = ''

  try {
    while (true) {
      const { done, value } = await reader.read()
      if (done) break
      buffer += decoder.decode(value, { stream: true })

      let boundary = buffer.indexOf('\n\n')
      while (boundary !== -1) {
        const raw = buffer.slice(0, boundary)
        buffer = buffer.slice(boundary + 2)
        const message = parseEvent(raw)
        if (message !== null) yield message
        boundary = buffer.indexOf('\n\n')
      }
    }
    buffer += decoder.decode()
    if (buffer.trim() !== '') {
      const message = parseEvent(buffer)
      if (message !== null) yield message
    }
  } finally {
    reader.releaseLock()
  }
}

async function createConversation(): Promise<string> {
  const res = await fetch(`${BASE_URL}/api/chat/conversations`, {
    method: 'POST',
    headers: { 'X-User-Id': USER_ID, 'Content-Type': 'application/json' },
    body: '{}',
  })
  if (!res.ok) {
    throw new Error(`Не удалось создать диалог: HTTP ${res.status}`)
  }
  const conversation = (await res.json()) as { id: string }
  return conversation.id
}

interface StreamResult {
  text: string
  card: string | null
  buttons: string[]
  error: string | null
}

async function send(
  conversationId: string,
  text: string,
): Promise<StreamResult> {
  const result: StreamResult = { text: '', card: null, buttons: [], error: null }

  const res = await fetch(`${BASE_URL}/api/chat/messages`, {
    method: 'POST',
    headers: {
      'X-User-Id': USER_ID,
      'Content-Type': 'application/json',
      Accept: 'text/event-stream',
    },
    body: JSON.stringify({ conversationId, text }),
  })

  if (!res.ok) {
    const body = await res.text()
    result.error = `ОШИБКА ${res.status} ${body}`
    return result
  }

  if (res.body) {
    for await (const message of parseSse(res.body)) {
      let event: Record<string, unknown>
      try {
        event = JSON.parse(message.data) as Record<string, unknown>
      } catch {
        continue
      }

      switch (message.event) {
        case 'delta':
          result.text += String(event.text ?? '')
          break
        case 'card': {
          const card = event.card as { title?: string; value?: string }
          result.card = `[card] ${card.title ?? ''}: ${card.value ?? ''}`
          break
        }
        case 'keyboard': {
          const rows = event.keyboard as Array<
            Array<{ kind?: string; label?: string; payload?: string }>
          >
          for (const row of rows) {
            for (const button of row) {
              if (button.kind === 'reply') {
                result.buttons.push(`[reply] ${button.label ?? ''}`)
              } else if (button.kind === 'callback') {
                result.buttons.push(`[callback] ${button.payload ?? ''}`)
              }
            }
          }
          break
        }
        case 'error':
          result.error = `ОШИБКА ${String(event.code ?? '')} ${String(event.message ?? '')}`
          break
        default:
          break
      }

      if (message.event === 'done' || message.event === 'error') break
    }
  }

  return result
}

function preview(text: string): string {
  const flat = text.replace(/\s+/g, ' ').trim()
  return flat.length > 90 ? `${flat.slice(0, 90)}… (${text.length} симв.)` : flat
}

async function main(): Promise<void> {
  const conversationId = await createConversation()

  for (const input of demoInputs) {
    console.log(`ВВОД [${input.id}]: ${preview(input.text)}`)
    const result = await send(conversationId, input.text)

    if (result.error) {
      console.log(result.error)
    } else {
      console.log(`ОТВЕТ: ${result.text.trim()}`)
      if (result.card) console.log(result.card)
      if (result.buttons.length > 0) console.log(result.buttons.join(' | '))
    }
    console.log('')
  }

  process.exitCode = 0
}

main().catch((error: unknown) => {
  console.error(error)
  process.exitCode = 1
})