import { describe, expect, it } from 'vitest'
import { parseSseStream } from './sse'

function streamFromChunks(chunks: Uint8Array[]): ReadableStream<Uint8Array> {
  return new ReadableStream<Uint8Array>({
    start(controller) {
      for (const chunk of chunks) controller.enqueue(chunk)
      controller.close()
    },
  })
}

async function collect(body: ReadableStream<Uint8Array>) {
  const out: { event: string; data: string }[] = []
  for await (const msg of parseSseStream(body)) out.push(msg)
  return out
}

const enc = new TextEncoder()

describe('parseSseStream', () => {
  it('buffers a JSON payload split across network chunks', async () => {
    const full = 'event: delta\ndata: {"messageId":"m1","text":"привет "}\n\n'
    // Split in the middle of the JSON body.
    const cut = 30
    const chunks = [enc.encode(full.slice(0, cut)), enc.encode(full.slice(cut))]
    const events = await collect(streamFromChunks(chunks))

    expect(events).toHaveLength(1)
    expect(events[0].event).toBe('delta')
    expect(JSON.parse(events[0].data)).toEqual({ messageId: 'm1', text: 'привет ' })
  })

  it('yields two consecutive events in order', async () => {
    const body =
      'event: start\ndata: {"a":1}\n\n' + 'event: done\ndata: {"b":2}\n\n'
    const events = await collect(streamFromChunks([enc.encode(body)]))

    expect(events.map((e) => e.event)).toEqual(['start', 'done'])
    expect(events.map((e) => e.data)).toEqual(['{"a":1}', '{"b":2}'])
  })

  it('tolerates CRLF line endings', async () => {
    const body = 'event: delta\r\ndata: {"x":1}\r\n\r\n'
    const events = await collect(streamFromChunks([enc.encode(body)]))

    expect(events).toHaveLength(1)
    expect(events[0].event).toBe('delta')
    expect(events[0].data).toBe('{"x":1}')
  })

  it('defaults unnamed events to "message"', async () => {
    const body = 'data: hello\n\n'
    const events = await collect(streamFromChunks([enc.encode(body)]))

    expect(events).toHaveLength(1)
    expect(events[0].event).toBe('message')
    expect(events[0].data).toBe('hello')
  })

  it('joins multiple data: lines with a newline', async () => {
    const body = 'event: delta\ndata: line1\ndata: line2\n\n'
    const events = await collect(streamFromChunks([enc.encode(body)]))

    expect(events).toHaveLength(1)
    expect(events[0].data).toBe('line1\nline2')
  })
})