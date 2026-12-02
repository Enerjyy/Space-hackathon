import { afterEach, describe, expect, it, vi } from 'vitest'
import { ApiError, sendCallback, sendMessage, USER_ID } from './chat'

const enc = new TextEncoder()

function sseResponse(chunks: string[], status = 200): Response {
  const stream = new ReadableStream<Uint8Array>({
    start(controller) {
      for (const chunk of chunks) controller.enqueue(enc.encode(chunk))
      controller.close()
    },
  })
  return new Response(stream, {
    status,
    headers: { 'Content-Type': 'text/event-stream' },
  })
}

afterEach(() => {
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

describe('sendMessage', () => {
  it('rejects empty and too-long text locally with 400 and no fetch', async () => {
    const fetchMock = vi.fn()
    vi.stubGlobal('fetch', fetchMock)

    await expect(sendMessage('c1', '   ', {})).rejects.toMatchObject({ status: 400 })
    await expect(sendMessage('c1', 'a'.repeat(2001), {})).rejects.toMatchObject({ status: 400 })
    expect(fetchMock).not.toHaveBeenCalled()
  })

  it('dispatches start, deltas, card, keyboard and done in order', async () => {
    const body =
      'event: start\ndata: {"conversationId":"c1","assistantMessageId":"a1","userMessage":{"id":"u1"}}\n\n' +
      'event: delta\ndata: {"messageId":"a1","text":"Привет "}\n\n' +
      'event: delta\ndata: {"messageId":"a1","text":"мир"}\n\n' +
      'event: card\ndata: {"messageId":"a1","card":{"title":"Расходы","value":"1000 ₽"}}\n\n' +
      'event: keyboard\ndata: {"messageId":"a1","keyboard":[[{"id":"b1","kind":"callback","payload":"p"}]]}\n\n' +
      'event: done\ndata: {"messageId":"a1","status":"done","createdAt":"2026-12-02T00:00:00Z"}\n\n'
    // Split into small chunks to exercise buffering mid-frame.
    const chunks = body.match(/[\s\S]{1,17}/g) ?? [body]
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(sseResponse(chunks)))

    const calls: string[] = []
    await sendMessage('c1', 'привет', {
      onStart: () => calls.push('start'),
      onDelta: (_id, text) => calls.push(`delta:${text}`),
      onCard: () => calls.push('card'),
      onKeyboard: () => calls.push('keyboard'),
      onDone: () => calls.push('done'),
    })

    expect(calls).toEqual([
      'start',
      'delta:Привет ',
      'delta:мир',
      'card',
      'keyboard',
      'done',
    ])
  })

  it('calls onError and resolves normally on an error event', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue(
        sseResponse([
          'event: error\ndata: {"code":"STREAM_ERROR","message":"boom","retryable":true}\n\n',
        ]),
      ),
    )

    const onError = vi.fn()
    await expect(sendMessage('c1', 'привет', { onError })).resolves.toBeUndefined()
    expect(onError).toHaveBeenCalledWith(
      expect.objectContaining({ code: 'STREAM_ERROR', retryable: true }),
    )
  })

  it('sends the X-User-Id header', async () => {
    const fetchMock = vi.fn().mockResolvedValue(sseResponse(['event: done\ndata: {"messageId":"a1"}\n\n']))
    vi.stubGlobal('fetch', fetchMock)

    await sendMessage('c1', 'привет', {})
    const [, init] = fetchMock.mock.calls[0]
    expect((init.headers as Record<string, string>)['X-User-Id']).toBe(USER_ID)
  })
})

describe('sendCallback', () => {
  it('throws ApiError(409) when the button was already pressed', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue(
        new Response(JSON.stringify({ code: 'BUTTON_ALREADY_PRESSED' }), { status: 409 }),
      ),
    )

    await expect(sendCallback('c1', 'pay', 'm1', 'b1')).rejects.toMatchObject({
      status: 409,
      code: 'BUTTON_ALREADY_PRESSED',
    })
  })

  it('throws a generic ApiError on other non-ok responses', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue(new Response('nope', { status: 500 })),
    )
    await expect(sendCallback('c1', 'pay')).rejects.toBeInstanceOf(ApiError)
  })
})