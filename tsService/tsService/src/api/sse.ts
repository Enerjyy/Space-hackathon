// Minimal Server-Sent Events parser.
//
// The backend streams `event:<name>\ndata:<json>\n\n` frames. Network chunks can
// split a frame anywhere (even in the middle of a JSON payload), so bytes are
// buffered until a blank-line boundary is seen. Nothing is lost or duplicated.

export interface SseMessage {
  event: string
  data: string
}

interface Boundary {
  index: number
  length: number
}

/** Find the earliest blank-line boundary (`\n\n` or `\r\n\r\n`) in `buf`. */
function findBoundary(buf: string): Boundary | null {
  const lf = buf.indexOf('\n\n')
  const crlf = buf.indexOf('\r\n\r\n')

  if (lf === -1 && crlf === -1) return null
  if (lf === -1) return { index: crlf, length: 4 }
  if (crlf === -1) return { index: lf, length: 2 }
  return lf < crlf ? { index: lf, length: 2 } : { index: crlf, length: 4 }
}

/** Parse a single raw event block (without the trailing blank line). */
function parseEvent(raw: string): SseMessage | null {
  let event = ''
  const dataLines: string[] = []

  for (const line of raw.split(/\r?\n/)) {
    if (line === '' || line.startsWith(':')) continue

    const colon = line.indexOf(':')
    const field = colon === -1 ? line : line.slice(0, colon)
    let value = colon === -1 ? '' : line.slice(colon + 1)
    // A single leading space after the colon is not part of the value.
    if (value.startsWith(' ')) value = value.slice(1)

    if (field === 'event') {
      event = value.trim()
    } else if (field === 'data') {
      dataLines.push(value)
    }
    // `id` / `retry` and unknown fields are ignored.
  }

  if (dataLines.length === 0) return null
  return { event: event === '' ? 'message' : event, data: dataLines.join('\n') }
}

export async function* parseSseStream(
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

      let boundary = findBoundary(buffer)
      while (boundary !== null) {
        const raw = buffer.slice(0, boundary.index)
        buffer = buffer.slice(boundary.index + boundary.length)
        const message = parseEvent(raw)
        if (message !== null) yield message
        boundary = findBoundary(buffer)
      }
    }

    // Flush any bytes the decoder held back, then emit a trailing frame that
    // arrived without a final blank line.
    buffer += decoder.decode()
    if (buffer.trim() !== '') {
      const message = parseEvent(buffer)
      if (message !== null) yield message
    }
  } finally {
    reader.releaseLock()
  }
}