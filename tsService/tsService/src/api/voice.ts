// Voice input: MediaRecorder on the client, transcription by the local
// whisper-service. Audio never leaves the docker network — the browser posts to
// the same nginx origin under /api/whisper/.

import { ApiError, USER_ID } from './chat'

export interface TranscribeResult {
  text: string
  language: string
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

export async function transcribe(blob: Blob): Promise<TranscribeResult> {
  const form = new FormData()
  form.append('file', blob, 'voice.webm')

  const res = await fetch('/api/whisper/transcribe', {
    method: 'POST',
    headers: { 'X-User-Id': USER_ID },
    body: form,
  })
  if (!res.ok) throw await toApiError(res)
  return (await res.json()) as TranscribeResult
}

export function isVoiceSupported(): boolean {
  return (
    typeof MediaRecorder !== 'undefined' &&
    typeof navigator !== 'undefined' &&
    typeof navigator.mediaDevices?.getUserMedia === 'function'
  )
}

function pickMimeType(): string | undefined {
  if (typeof MediaRecorder === 'undefined') return undefined
  const candidates = ['audio/webm;codecs=opus', 'audio/mp4']
  return candidates.find((type) => MediaRecorder.isTypeSupported(type))
}

export class VoiceRecorder {
  private recorder: MediaRecorder | null = null
  private stream: MediaStream | null = null
  private chunks: BlobPart[] = []
  private readonly mimeType: string | undefined

  constructor() {
    this.mimeType = pickMimeType()
  }

  async start(): Promise<void> {
    this.stream = await navigator.mediaDevices.getUserMedia({ audio: true })
    this.chunks = []

    const options: MediaRecorderOptions = {}
    if (this.mimeType) options.mimeType = this.mimeType

    const recorder = new MediaRecorder(this.stream, options)
    recorder.ondataavailable = (event) => {
      if (event.data && event.data.size > 0) this.chunks.push(event.data)
    }
    this.recorder = recorder
    recorder.start()
  }

  stop(): Promise<Blob> {
    return new Promise<Blob>((resolve, reject) => {
      const recorder = this.recorder
      if (!recorder) {
        reject(new Error('VoiceRecorder.stop() called before start()'))
        return
      }

      const mime = recorder.mimeType || this.mimeType || 'audio/webm'
      recorder.onstop = () => {
        const blob = new Blob(this.chunks, { type: mime })
        this.releaseStream()
        this.recorder = null
        resolve(blob)
      }
      recorder.stop()
    })
  }

  private releaseStream(): void {
    this.stream?.getTracks().forEach((track) => track.stop())
    this.stream = null
  }
}