import { afterEach, describe, expect, it, vi } from 'vitest'
import { ApiError } from './chat'
import { isVoiceSupported, transcribe } from './voice'

afterEach(() => {
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

describe('transcribe', () => {
  it('posts multipart with a "file" field and returns {text, language}', async () => {
    const fetchMock = vi.fn().mockResolvedValue(
      new Response(JSON.stringify({ text: 'привет', language: 'ru' }), { status: 200 }),
    )
    vi.stubGlobal('fetch', fetchMock)

    const result = await transcribe(new Blob(['audio-bytes'], { type: 'audio/webm' }))
    expect(result).toEqual({ text: 'привет', language: 'ru' })

    const [url, init] = fetchMock.mock.calls[0]
    expect(url).toBe('/api/whisper/transcribe')
    const body = init.body as FormData
    expect(body).toBeInstanceOf(FormData)
    const file = body.get('file')
    expect(file).toBeInstanceOf(Blob)
    expect((file as File).name).toBe('voice.webm')
  })

  it('throws ApiError on a 500 response', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue(new Response('boom', { status: 500 })),
    )

    const error = await transcribe(
      new Blob(['x'], { type: 'audio/webm' }),
    ).catch((e: unknown) => e)
    expect(error).toBeInstanceOf(ApiError)
    expect((error as ApiError).status).toBe(500)
  })
})

describe('isVoiceSupported', () => {
  it('returns false when navigator.mediaDevices is unavailable', () => {
    vi.stubGlobal('MediaRecorder', class {})
    vi.stubGlobal('navigator', { mediaDevices: undefined })

    expect(isVoiceSupported()).toBe(false)
  })
})