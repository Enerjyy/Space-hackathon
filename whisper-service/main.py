"""Local speech-to-text service (FastAPI + faster-whisper).

The model is loaded lazily on first transcription so that /health stays fast and
the test-suite never downloads weights. Audio never leaves the docker network.
"""

import os
import tempfile
from typing import Optional

from fastapi import FastAPI, File, HTTPException, UploadFile

app = FastAPI(title="whisper-service")

WHISPER_MODEL = os.getenv("WHISPER_MODEL", "small")
WHISPER_COMPUTE_TYPE = os.getenv("WHISPER_COMPUTE_TYPE", "int8")

_model = None


def get_model():
    """Lazily build a singleton WhisperModel (imported lazily to stay light)."""
    global _model
    if _model is None:
        from faster_whisper import WhisperModel

        _model = WhisperModel(WHISPER_MODEL, compute_type=WHISPER_COMPUTE_TYPE)
    return _model


@app.get("/health")
def health() -> dict:
    return {"status": "ok", "model": WHISPER_MODEL}


@app.post("/transcribe")
async def transcribe(file: UploadFile = File(...)) -> dict:
    data = await file.read()
    if not data:
        raise HTTPException(status_code=400, detail="Empty audio file")

    content_type = file.content_type or ""
    if not (
        content_type.startswith("audio/")
        or content_type == "application/octet-stream"
    ):
        raise HTTPException(
            status_code=415, detail="Unsupported media type: expected audio/*"
        )

    suffix = os.path.splitext(file.filename or "")[1] or ".webm"
    tmp = tempfile.NamedTemporaryFile(delete=False, suffix=suffix)
    try:
        tmp.write(data)
        tmp.close()

        model = get_model()
        segments, info = model.transcribe(tmp.name)
        text = "".join(segment.text for segment in segments)
        language: Optional[str] = getattr(info, "language", None) or ""
        return {"text": text, "language": language}
    finally:
        try:
            os.unlink(tmp.name)
        except OSError:
            pass


if __name__ == "__main__":
    import uvicorn

    uvicorn.run(app, host="0.0.0.0", port=8000)