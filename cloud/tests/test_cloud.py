import base64
import hashlib
import io
import json
import wave
import zipfile
from pathlib import Path

import httpx
import pytest
import yaml
from fastapi.testclient import TestClient

from kungur_cloud import main, notes, worker
from kungur_cloud.api.oauth import GRANT
from kungur_cloud.db import db
from kungur_cloud.providers import llm

U = "/api/ui"
N = U + "/notes"
S = U + "/settings"
D = U + "/devices"
ACCOUNT = {"username": "test", "password": "test-only"}
CSRF = {"X-Requested-With": "KungurUI"}


def wav(frames=1600, rate=16000):
    buf = io.BytesIO()
    with wave.open(buf, "wb") as w:
        w.setparams((1, 2, rate, 0, "NONE", ""))
        w.writeframes(bytes(frames * 2))
    return buf.getvalue()


@pytest.fixture
def client(tmp_path, monkeypatch):
    import os

    for key in list(os.environ):
        if key.startswith("KUNGUR_"):
            monkeypatch.delenv(key)
    monkeypatch.setenv("KUNGUR_DATA_DIR", str(tmp_path))
    monkeypatch.setattr(main, "DIST", tmp_path / "dist")
    with TestClient(main.app, base_url="http://localhost:8080") as c:
        yield c


@pytest.fixture
def c(client):
    client.headers.update(CSRF)
    assert client.post(U + "/auth/setup", json=ACCOUNT).status_code == 200
    return client


def pat(c, **kw):
    d = c.post(D, json=dict(name="Capsule", **kw))
    assert d.status_code == 201
    return {"Authorization": "Bearer " + d.json()["token"]}


@pytest.fixture
def h(c):
    return pat(c) | {"Content-Type": "audio/wav"}


@pytest.fixture
def calls(monkeypatch, client):
    monkeypatch.setenv("KUNGUR_ASR_API_KEY", "mock")
    monkeypatch.setenv("KUNGUR_LLM_API_KEY", "mock")
    result = []

    def post(url, **kwargs):
        result.append((url, kwargs))
        if "transcriptions" in url:
            if "json" in kwargs and "input_audio" in kwargs["json"]:
                raw = base64.b64decode(kwargs["json"]["input_audio"]["data"])
                stream = io.BytesIO(raw)
            else:
                stream = kwargs["files"]["file"][1]
            with wave.open(stream) as w:
                assert (w.getframerate(), w.getnchannels()) == (16000, 1)
            obj = {"text": "Стенограмма"}
        elif "messages" in url:
            obj = {"content": [{"text": "invalid"}]}
        elif "completions" in url:
            obj = {
                "choices": [
                    {
                        "message": {
                            "content": json.dumps(
                                dict(
                                    title="Title",
                                    summary="Summary",
                                    tags=["abc"],
                                    action_items=["Check"],
                                )
                            )
                        }
                    }
                ]
            }
        elif "sendMessage" in url:
            obj = {"ok": True}
        else:
            raise AssertionError
        return httpx.Response(200, json=obj, request=httpx.Request("POST", url))

    monkeypatch.setattr(httpx, "post", post)
    return result


def test_setup_login_csrf(client):
    a = U + "/auth"
    assert client.get(a + "/status").json() == dict(
        initialized=False, authenticated=False, username=None
    )
    assert client.post(a + "/setup", json=ACCOUNT).status_code == 403
    assert client.get(N).status_code == 401
    client.headers.update(CSRF)
    assert (
        client.post(a + "/setup", json=ACCOUNT | dict(password="short")).status_code
        == 422
    )
    res = client.post(a + "/setup", json=ACCOUNT)
    assert "HttpOnly" in res.headers["set-cookie"] and "kungur_session" in res.cookies
    assert client.post(a + "/setup", json=ACCOUNT).status_code == 409
    assert client.get(a + "/status").json()["authenticated"]
    assert (
        client.delete(N + "/bad", headers={"X-Requested-With": "wrong"}).status_code
        == 403
    )
    assert client.post(a + "/logout").is_success
    assert client.get(D).status_code == 401
    assert (
        client.post(a + "/login", json=ACCOUNT | dict(password="wrong")).status_code
        == 401
    )
    assert client.post(a + "/login", json=ACCOUNT).is_success


def test_devices(c):
    obj = c.post(
        D, json={"name": "Test", "expires_days": 1, "scopes": ["status:read"]}
    ).json()
    token = obj["token"]
    assert token.startswith("arc_pat_") and obj["config_snippet"]["api_key"] == token
    path = D + "/" + obj["device"]["id"]
    h = {"Authorization": "Bearer " + token}
    assert c.patch(path, json={"name": "New"}).is_success
    assert c.get("/oauth/me", headers=h).json()["name"] == "New"
    assert c.post("/ingest", headers=h, content=wav()).status_code == 403
    assert token not in c.get(D).text
    with db() as con:
        assert (
            con.execute("SELECT hash FROM devices").fetchone()[0]
            == hashlib.sha256(token.encode()).hexdigest()
        )
    assert c.delete(path).is_success
    assert c.get("/oauth/me", headers=h).status_code == 401


def test_oauth(c):
    p = dict(client_id="kungur-capsule")
    start = c.post("/oauth/device/code", data=p).json()
    grant = p | dict(grant_type=GRANT, device_code=start["device_code"])

    def exchange():
        return c.post("/oauth/token", json=grant).json()

    assert exchange()["error"] == "authorization_pending"
    assert exchange()["error"] == "slow_down"
    assert start["user_code"] in c.get(start["verification_uri_complete"]).text
    assert c.post(
        U + "/oauth/approve", json=dict(user_code=start["user_code"], approve=True)
    ).is_success
    with db(True) as con:
        con.execute("UPDATE oauth_device_codes SET next_poll=0")
    first = exchange()
    assert exchange()["error"] == "invalid_grant"
    grant = p | dict(grant_type="refresh_token", refresh_token=first["refresh_token"])
    second = exchange()
    assert (
        first["device_id"] == second["device_id"]
        and exchange()["error"] == "invalid_grant"
    )
    h = {"Authorization": "Bearer " + second["access_token"]}
    assert c.get("/oauth/me", headers=h).is_success
    assert (
        c.post("/oauth/revoke", data=p | dict(token=second["refresh_token"])).json()
        == {}
    )
    assert c.get("/oauth/me", headers=h).status_code == 401


def test_ingest_and_worker(c, h, calls):
    assert c.get("/health").json() == dict(
        ok=True, service="kungur-cloud", version="0.1.0"
    )
    assert c.get("/v1/capabilities").json()["max_upload_bytes"] == 33554432
    c.put(
        S,
        json=dict(
            llm=dict(provider="openai_compatible"),
            telegram=dict(enabled=True, include_transcript=False),
        ),
    )
    data = wav(800, 8000)

    def send(url="/ingest"):
        return c.post(
            url, headers=h | {"X-Filename": "20261224_173000_NOTE.wav"}, content=data
        )

    resp = send()
    assert resp.status_code == 202 and resp.json()["status"] == "queued"
    url = resp.json()["status_url"]
    assert send().json() == resp.json()
    assert c.get(url + "/transcript", headers=h).status_code == 404
    assert c.get(url, headers=pat(c)).status_code == 404
    assert worker.step() and not worker.step()
    assert c.get(url, headers=h).json()["state"] == "completed"
    assert send("/ingest?wait=1").json()["summary"] == "Summary"
    assert c.get(url + "/transcript", headers=h).text == "Стенограмма"
    id = resp.json()["id"]
    obj = c.get(N + "/" + id).json()
    assert (
        obj["duration_sec"] == pytest.approx(0.1)
        and obj["recorded_at"] == "2026-12-24T17:30:00Z"
    )
    assert obj["telegram_sent"] and obj["markdown_exported"]
    assert "Стенограмма" not in calls[-1][1]["json"]["text"]
    for path in (url + "/audio", obj["audio_url"]):
        res = c.get(path, headers=h | {"Range": "bytes=1-7"})
        assert (
            res.status_code == 206
            and res.content == data[1:8]
            and res.headers["accept-ranges"] == "bytes"
        )
    md = c.get(obj["markdown_url"])
    assert (
        "attachment" in md.headers["content-disposition"] and "- [ ] Check" in md.text
    )
    assert yaml.safe_load(md.text.split("---")[1])["tags"] == ["abc"]
    assert (
        Path(c.get(S).json()["markdown_export"]["export_dir"]) / (id + ".md")
    ).read_bytes() == md.content
    assert (
        zipfile.ZipFile(io.BytesIO(c.get(U + "/export.zip").content)).read(id + ".md")
        == md.content
    )
    assert c.post(url + "/retry-transcription", headers=h).status_code == 202


def test_meeting(c, h, calls):
    def send(i, data, **extra):
        return c.post(
            "/ingest",
            content=data,
            headers=h
            | {
                "X-Input-Type": "meeting",
                "X-Meeting-Id": "m",
                "X-Segment-Index": str(i),
            }
            | extra,
        )

    assert send(1, wav(), **{"X-Segment-Last": "yes"}).json()["expected"] == 2
    assert send(1, wav()).json()["buffered"] == 1
    assert send(1, wav(2)).status_code == 409
    assert not worker.step()
    assert send(0, wav(3200)).status_code == 202
    assert worker.step()
    assert c.get("/status/m", headers=h).json()["status"] == "done"
    assert c.get(N).json()["items"][0]["duration_sec"] == pytest.approx(0.3)
    assert send(0, wav(3200)).is_success and not worker.step()


def test_v1(c, h):
    data = wav()
    url = "/v1/notes"
    h = h | {"Idempotency-Key": "a" * 16}
    assert (
        c.post(
            url, headers=h | {"X-Content-SHA256": "0" * 64}, content=data
        ).status_code
        == 422
    )
    assert (
        c.post(url, headers=h | {"Idempotency-Key": "bad"}, content=data).status_code
        == 400
    )
    res = c.post(
        url,
        headers=h | {"X-Content-SHA256": hashlib.sha256(data).hexdigest()},
        content=data,
    )
    assert (
        res.status_code == 202
        and res.json()["audio_durable"]
        and res.json()["size_bytes"] == len(data)
    )
    assert c.post(url, headers=h, content=data).json() == res.json()
    assert c.post(url, headers=h, content=wav(1)).status_code == 409


def test_text_and_crud(c, h):
    for mime, data in [("text/plain", "One"), ("application/json", '{"text":"Two"}')]:
        assert (
            c.post(
                "/ingest",
                headers=h | {"Content-Type": mime, "X-Input-Type": "text"},
                content=data,
            ).status_code
            == 202
        )
        assert worker.step()
    obj = c.post(N + "/upload", data=dict(text="Пример", title="Идея")).json()
    assert worker.step()
    path = N + "/" + obj["id"]
    fields = dict(
        title="Новый",
        summary="ABC",
        tags=["idea"],
        action_items=[dict(text="Go", done=True)],
        transcript="Текст",
    )
    assert c.patch(path, json=fields).json().items() >= fields.items()
    assert (
        c.get(N, params=dict(tag="idea", q="тЕК", status="ready")).json()["total"] == 1
    )
    assert c.post(path + "/reprocess", json=dict(stage="llm")).status_code == 202
    assert worker.step()
    assert c.delete(path).is_success and c.get(path).status_code == 404
    assert (
        c.post(N + "/upload", files={"file": ("a.wav", wav(), "audio/wav")}).status_code
        == 202
    )


def test_settings(c, calls):
    cfg = c.get(S).json()
    secret = "dummy-for-tests"
    cfg["asr"].update(provider="openrouter", api_key=secret)
    cfg["llm"].update(provider="anthropic", api_key=secret)
    cfg["telegram"].update(bot_token=secret)
    res = c.put(S, json=cfg)
    assert secret not in res.text and res.json()["asr"]["has_api_key"]
    assert c.put(S, json=res.json()).json() == res.json()
    for kind in ("asr", "llm", "telegram"):
        assert c.post(S + "/test-" + kind).json()["ok"]
    assert calls[0][0] == "https://openrouter.ai/api/v1/audio/transcriptions"
    assert calls[1][1]["headers"]["x-api-key"] == secret
    assert not c.put(S, json={"telegram": {"clear_bot_token": True}}).json()[
        "telegram"
    ]["has_bot_token"]
    assert llm.parse("bad", "fallback")["title"] == "fallback"


def test_recovery(c, h, calls, monkeypatch):
    c.put(S, json={"telegram": {"enabled": True}})
    id = c.post("/ingest", content=wav(), headers=h).json()["id"]
    with db(True) as con:
        con.execute("UPDATE jobs SET running=1")
    worker.recover()
    with monkeypatch.context() as m:

        def fail(*args):
            raise RuntimeError("secret")

        m.setattr(worker.telegram, "send", fail)
        assert worker.step() and not worker.step()
    with db(True) as con:
        assert con.execute("SELECT stage FROM jobs").fetchone()[0] == "delivery"
        con.execute("UPDATE jobs SET due=0")
    assert worker.step() and notes.get(id)["status"] == "ready" and len(calls) == 2


def test_errors(c, h):
    assert c.post("/ingest", content=wav()).status_code == 401
    assert c.post("/ingest", headers=h).status_code == 400
    assert (
        c.post(
            "/ingest", headers=h | {"X-Input-Type": "unknown"}, content=b"x"
        ).status_code
        == 400
    )
    assert (
        c.post("/ingest", headers=h | {"Content-Type": "bad"}, content=b"x").status_code
        == 415
    )
    assert (
        c.post("/ingest", headers=h, content=bytes(notes.LIMIT + 1)).status_code == 413
    )
    assert c.get("/api/unknown").status_code == 404
    assert "KungurAI" in c.get("/library").text
    main.DIST.mkdir()
    (main.DIST / "index.html").write_text("spa")
    assert c.get("/library").text == "spa"


def test_opus(tmp_path, monkeypatch):
    from kungur_cloud.providers import asr

    def check(url, files, **kwargs):
        assert files["file"][2] == "audio/ogg"
        assert files["file"][1].read(4) == b"OggS"
        return httpx.Response(
            200, json=dict(text="ok"), request=httpx.Request("POST", url)
        )

    monkeypatch.setattr(httpx, "post", check)
    path = tmp_path / "large.wav"
    path.write_bytes(wav(16000 * 660))
    text, seconds = asr.transcribe(
        dict(
            provider="openai_compatible",
            base_url="https://example.org",
            api_key="",
            model="test",
            language="ru",
        ),
        path,
    )
    assert text == "ok" and seconds == 660


def test_concurrency(c, h):
    from concurrent.futures import ThreadPoolExecutor

    def upload(i):
        return c.post("/ingest", content=wav(), headers=h).json()["id"]

    with ThreadPoolExecutor(max_workers=5) as pool:
        assert len(set(pool.map(upload, range(10)))) == 1
    with db() as con:
        assert con.execute("SELECT COUNT(*) FROM jobs").fetchone()[0] == 1
        assert con.execute("PRAGMA journal_mode").fetchone()[0] == "wal"
        assert con.execute("PRAGMA synchronous").fetchone()[0] == 2


def test_embedded(client, monkeypatch):
    monkeypatch.setenv("KUNGUR_EMBEDDED_WORKER", "true")
    with TestClient(main.app, base_url="https://testserver", headers=CSRF) as c:
        assert "Secure" in c.post(U + "/auth/setup", json=ACCOUNT).headers["set-cookie"]
        h = pat(c) | {"X-Input-Type": "text", "Content-Type": "text/plain"}
        res = c.post("/ingest?wait=1", content="Hello", headers=h)
        assert res.status_code == 200 and res.json()["transcript"] == "Hello"


def test_env_and_provider_errors(c, monkeypatch):
    monkeypatch.setenv("KUNGUR_TIMEZONE", "Asia/Tokyo")
    assert c.get(S).json()["timezone"] == "Asia/Tokyo"
    assert c.put(S, json={"timezone": "UTC"}).json()["timezone"] == "UTC"
    assert c.put(S, json={"timezone": "invalid"}).status_code == 422
    assert c.get(S).json()["timezone"] == "UTC"

    def fail(*args, **kwargs):
        raise RuntimeError("sensitive")

    monkeypatch.setattr(httpx, "post", fail)
    res = c.post(S + "/test-telegram")
    assert not res.json()["ok"] and "sensitive" not in res.text


def test_denial_and_expiry(c):
    for expired in [False, True]:
        p = {"client_id": "test"}
        codes = c.post("/oauth/device/code", json=p).json()
        if expired:
            with db(True) as con:
                con.execute("UPDATE oauth_device_codes SET expires=0")
        else:
            assert c.post(
                U + "/oauth/approve",
                json=dict(user_code=codes["user_code"], approve=False),
            ).is_success
        res = c.post(
            "/oauth/token",
            data=p | dict(device_code=codes["device_code"], grant_type=GRANT),
        )
        assert res.json()["error"] == ("expired_token" if expired else "access_denied")


def test_no_audio_sent_before_configuration(c, h, monkeypatch):
    def forbidden(*args, **kwargs):
        pytest.fail("unconfigured cloud provider contacted")

    monkeypatch.setattr(httpx, "post", forbidden)
    id = c.post("/ingest", content=wav(), headers=h).json()["id"]
    assert worker.step()
    n = notes.get(id)
    assert n["status"] == "failed" and "API key" in n["error_message"]


def test_ogg(c, h, calls, tmp_path):
    import subprocess

    source = tmp_path / "source.wav"
    source.write_bytes(wav())
    data = subprocess.check_output(
        ["ffmpeg", "-v", "error", "-i", source, "-c:a", "libopus", "-f", "ogg", "-"]
    )
    res = c.post(
        "/v1/notes",
        content=data,
        headers=h
        | {"Content-Type": "audio/ogg", "Idempotency-Key": "ogg-upload-test-01"},
    )
    assert res.status_code == 202 and worker.step()
    assert c.get(res.json()["audio_url"], headers=h).content == data
    assert c.get(res.json()["status_url"], headers=h).json()["state"] == "completed"


def test_downloads_require_session(client):
    for url in ("/downloads", "/downloads/android.apk"):
        assert client.get(U + url).status_code == 401


def test_downloads_missing(c, tmp_path, monkeypatch):
    from kungur_cloud.api import ui_api

    monkeypatch.setattr(ui_api, "APP_DOWNLOADS", tmp_path / "app")
    monkeypatch.setattr(ui_api, "ANDROID_OUTPUT", tmp_path / "build")
    monkeypatch.setenv("KUNGUR_APK_VERSION", "0.5.5")
    response = c.get(U + "/downloads")
    assert response.status_code == 200
    assert response.json() == {
        "android_apk": {
            "available": False,
            "filename": "KungurAI-Sync.apk",
            "version": None,
            "size_bytes": None,
            "sha256": None,
            "download_url": U + "/downloads/android.apk",
        }
    }
    assert c.get(U + "/downloads/android.apk").status_code == 404


def test_downloads_override(c, tmp_path, monkeypatch):
    apk = tmp_path / "custom.apk"
    data = b"PK\x03\x04\x00\xfftest"
    apk.write_bytes(data)
    (tmp_path / "downloads").mkdir()
    (tmp_path / "downloads/KungurAI-Sync.apk").write_bytes(b"other")
    monkeypatch.setenv("KUNGUR_APK_PATH", str(apk))
    monkeypatch.setenv("KUNGUR_APK_VERSION", "1.2.3")
    response = c.get(U + "/downloads")
    assert response.status_code == 200
    assert response.json() == {
        "android_apk": {
            "available": True,
            "filename": "KungurAI-Sync.apk",
            "version": "1.2.3",
            "size_bytes": len(data),
            "sha256": hashlib.sha256(data).hexdigest(),
            "download_url": U + "/downloads/android.apk",
        }
    }
    result = c.get(response.json()["android_apk"]["download_url"])
    assert result.status_code == 200
    assert result.headers["content-type"] == "application/vnd.android.package-archive"
    assert result.headers["content-disposition"] == 'attachment; filename="KungurAI-Sync.apk"'
    assert result.headers["cache-control"] == "no-store"
    assert result.content == data


def test_downloads_search_order(c, tmp_path, monkeypatch):
    from kungur_cloud.api import ui_api

    monkeypatch.setenv("KUNGUR_APK_PATH", str(tmp_path / "missing.apk"))
    monkeypatch.setattr(ui_api, "APP_DOWNLOADS", tmp_path / "app")
    monkeypatch.setattr(ui_api, "ANDROID_OUTPUT", tmp_path / "build")
    for name in (
        "build/debug/app-debug.apk",
        "build/release/app-release.apk",
        "app/alt.apk",
        "app/KungurAI-Sync.apk",
        "downloads/b.apk",
        "downloads/a.apk",
        "downloads/KungurAI-Sync.apk",
    ):
        path = tmp_path / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(name.encode())
        assert c.get(U + "/downloads/android.apk").content == name.encode()
