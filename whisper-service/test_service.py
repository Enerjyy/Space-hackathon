import io

from fastapi.testclient import TestClient

import main

client = TestClient(main.app)


class _Segment:
    def __init__(self, text: str) -> None:
        self.text = text


class _Info:
    language = "ru"


class _FakeModel:
    def transcribe(self, audio_path: str):
        return [_Segment("привет")], _Info()


def test_health() -> None:
    response = client.get("/health")
    assert response.status_code == 200
    assert response.json()["status"] == "ok"


def test_transcribe_returns_text_and_language(monkeypatch) -> None:
    monkeypatch.setattr(main, "get_model", lambda: _FakeModel())
    files = {"file": ("test.wav", io.BytesIO(b"RIFF....WAVEfake"), "audio/wav")}

    response = client.post("/transcribe", files=files)

    assert response.status_code == 200
    assert response.json() == {"text": "привет", "language": "ru"}


def test_transcribe_rejects_non_audio(monkeypatch) -> None:
    monkeypatch.setattr(main, "get_model", lambda: _FakeModel())
    files = {"file": ("note.txt", io.BytesIO(b"hello"), "text/plain")}

    response = client.post("/transcribe", files=files)

    assert response.status_code == 415


def test_transcribe_rejects_empty_file(monkeypatch) -> None:
    monkeypatch.setattr(main, "get_model", lambda: _FakeModel())
    files = {"file": ("empty.wav", io.BytesIO(b""), "audio/wav")}

    response = client.post("/transcribe", files=files)

    assert response.status_code == 400