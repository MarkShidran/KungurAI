"""Contract boundaries. All storage is temporary and provider calls are local doubles."""

import hashlib
import io
import zipfile
from pathlib import Path

import httpx
import pytest
import yaml
from test_cloud import ACCOUNT, CSRF, D, N, S, U, pat, wav

from kungur_cloud import main, worker
from kungur_cloud.config import settings
from kungur_cloud.db import db

pytest_plugins = ["test_cloud"]

V = "/v1/notes"
KEY = {"Idempotency-Key": "A" * 16}
LIMIT = 32 * 1024**2
param = pytest.mark.parametrize


def test_password_boundary(client):
    client.headers.update(CSRF)
    url = U + "/auth/setup"
    assert client.post(url, json=ACCOUNT | {"password": "a" * 7}).status_code in (
        400,
        422,
    )
    valid = ACCOUNT | {"password": "a" * 8}
    assert client.post(url, json=valid).status_code == 200
    assert client.post(url, json=ACCOUNT).status_code == 409
    assert client.post(U + "/auth/logout").is_success
    assert client.post(U + "/auth/login", json=ACCOUNT).status_code == 401
    assert client.get(N).status_code == 401
    assert client.post(U + "/auth/login", json=valid).is_success


@param(
    "method,path",
    [
        ("POST", U + "/auth/logout"),
        ("PUT", S),
        ("PATCH", N + "/missing"),
        ("DELETE", D + "/missing"),
    ],
)
def test_csrf(c, method, path):
    del c.headers["X-Requested-With"]
    assert c.request(method, path, json={}).status_code == 403
    assert c.get(N).is_success


@param("suffix", ["audio", "markdown"])
def test_note_traversal(c, suffix):
    assert c.get(f"{N}/%2e%2e%2foutside/{suffix}").status_code in (400, 404, 422)


@param("target", ["%2e%2e/outside", "%2e%2e/%2e%2e/etc/passwd", "link"])
def test_spa_containment(client, tmp_path, target):
    main.DIST.mkdir()
    (main.DIST / "index.html").write_text("shell")
    outside = tmp_path / "outside"
    outside.write_text("private fixture")
    (main.DIST / "link").symlink_to(outside)
    response = client.get("/" + target)
    assert response.status_code in (400, 403, 404) or (
        response.status_code == 200 and response.content == b"shell"
    )


@param("url", ["/ingest", V])
@param("reason", ["expired", "revoked", "scope"])
def test_pat(c, url, reason):
    auth = pat(c, scopes=["status:read"] if reason == "scope" else ["ingest:note"])
    if reason == "expired":
        with db(True) as conn:
            conn.execute("UPDATE devices SET expires=1")
    if reason == "revoked":
        assert c.delete(D + "/" + c.get(D).json()["items"][0]["id"]).is_success
    assert c.post(
        url, headers=auth | KEY | {"Content-Type": "audio/wav"}, content=wav()
    ).status_code == (403 if reason == "scope" else 401)
    assert c.get(N).json()["total"] == 0


@param("url", ["/ingest", V])
@param("code", [400, 413, 415, 202])
def test_upload_limits(c, h, url, code):
    headers = h | KEY
    if code == 415:
        headers["Content-Type"] = "image/png"
    data = {400: b"", 415: wav()}.get(code)
    if data is None:
        data = wav((LIMIT - 44) // 2) + (b"x" if code == 413 else b"")
    assert c.post(url, headers=headers, content=data).status_code == code
    assert c.get(N).json()["total"] == int(code == 202)


@param("key", ["", "a" * 15, "a" * 129, "." + "a" * 15, "a" * 15 + "/", "A" * 15 + " "])
def test_invalid_key(c, h, key):
    assert c.post(
        V, headers=h | {"Idempotency-Key": key}, content=wav()
    ).status_code in (400, 422)


@param("length", [16, 128])
def test_key_binding(c, h, length):
    headers = h | {"Idempotency-Key": "A" + "_" * (length - 1)}
    assert (
        c.post(
            V, headers=headers | {"X-Content-SHA256": "0" * 64}, content=wav()
        ).status_code
        == 422
    )
    first = c.post(V, headers=headers, content=wav())
    assert first.status_code == 202
    assert c.post(V, headers=headers, content=wav(100)).status_code == 409
    assert c.post(V, headers=headers, content=wav()).json() == first.json()
    other = pat(c)
    assert c.get(first.json()["audio_url"], headers=other).status_code == 404
    assert c.post(V, headers=headers | other, content=wav(100)).status_code == 202


def segment(c, h, i, data, total=3):
    return c.post(
        "/ingest",
        headers=h
        | {
            "X-Input-Type": "meeting",
            "X-Meeting-Id": "edge",
            "X-Segment-Index": str(i),
            "X-Segment-Total": str(total),
        },
        content=data,
    )


@param("index", [3, 4])
def test_invalid_segment(c, h, tmp_path, index):
    audio = tmp_path / "audio"
    before = set(audio.glob("*"))
    assert segment(c, h, index, wav()).status_code in (400, 409)
    assert c.get("/status/edge", headers=h).status_code == 404
    assert set(audio.glob("*")) == before, (
        "Rejected segment left an unreferenced audio file"
    )


def test_meeting_order(c, h, calls, monkeypatch):
    parts = [wav(800 + i) for i in range(3)]
    join = worker.asr.join

    def verify(paths, dest):
        assert [Path(p).read_bytes() for p in paths] == parts
        return join(paths, dest)

    monkeypatch.setattr(worker.asr, "join", verify)
    for count, i in enumerate((2, 0, 1), 1):
        assert segment(c, h, i, parts[i]).json()["buffered"] == count
        assert segment(c, h, i, parts[i]).json()["buffered"] == count
        assert segment(c, h, i, wav()).status_code == 409
        if count < 3:
            assert not worker.step()
    assert worker.step()
    assert c.get("/status/edge", headers=h).json()["status"] == "done"
    assert segment(c, h, 2, parts[2]).is_success and not worker.step()
    assert len(calls) == 1


def upload(c, h, data=None, url="/ingest"):
    r = c.post(url, headers=h | KEY, content=wav() if data is None else data)
    assert r.status_code == 202
    return N + "/" + r.json()["id"]


@param("base", [V, N])
@param("value", ["0-99", "100-", "-10", "3000-9000", "99999-", "99-2", "bad"])
def test_range(c, h, base, value):
    data = wav()
    path = upload(c, h).replace(N, base) + "/audio"
    r = c.get(path, headers=h | {"Range": "bytes=" + value})
    if value == "99999-":
        assert r.status_code == 416
    elif value in ("bad", "99-2"):
        assert r.status_code in (400, 416) or (
            r.status_code == 200 and r.content == data
        )
    else:
        start, end = {
            "0-99": (0, 100),
            "100-": (100, len(data)),
            "-10": (len(data) - 10, len(data)),
            "3000-9000": (3000, len(data)),
        }[value]
        assert r.status_code == 206 and r.content == data[start:end]
        assert r.headers["content-range"] == f"bytes {start}-{end - 1}/{len(data)}"


def exhaust(c, path, data):
    for attempt in range(4):
        assert worker.step()
        assert c.get(path + "/audio").content == data
        assert not worker.step()
        assert c.get(path).json()["status"] == ("failed" if attempt == 3 else "queued")
        with db(True) as conn:
            conn.execute("UPDATE jobs SET due=0")
    assert not worker.step()


@param("url", ["/ingest", V])
@param("data", [b"invalid", wav()[:30]], ids=["corrupt", "truncated"])
def test_bad_wav(c, h, calls, data, url):
    r = c.post(url, headers=h | KEY, content=data)
    if r.status_code not in (400, 415, 422):
        assert r.status_code == 202
        exhaust(c, N + "/" + r.json()["id"], data)
    assert not calls


@param("failure", ["timeout", "503"])
def test_asr_failure(c, h, calls, monkeypatch, failure):
    attempts = []

    def fail(url, **kwargs):
        attempts.append(url)
        if failure == "timeout":
            raise httpx.ReadTimeout("timeout")
        return httpx.Response(503, request=httpx.Request("POST", url))

    monkeypatch.setattr(httpx, "post", fail)
    exhaust(c, upload(c, h), wav())
    assert len(attempts) == 4


def test_empty_transcript(c, h, calls, monkeypatch):
    monkeypatch.setattr(
        httpx,
        "post",
        lambda url, **kw: httpx.Response(
            200, json={"text": "  "}, request=httpx.Request("POST", url)
        ),
    )
    path = upload(c, h)
    assert worker.step()
    note = c.get(path).json()
    assert c.get(path + "/audio").content == wav()
    assert note["status"] in ("failed", "queued") or (
        note["status"] == "ready" and note["transcript"] == "" and note["title"]
    )


@param("broken", ["message", "envelope"])
def test_llm_fallback(c, h, calls, monkeypatch, broken):
    assert c.put(S, json={"llm": {"provider": "openai_compatible"}}).is_success

    def post(url, **kwargs):
        payload = (
            {"json": {"choices": [{"message": {"content": "{broken"}}]}}
            if broken == "message"
            else {"content": b"invalid"}
        )
        return httpx.Response(200, request=httpx.Request("POST", url), **payload)

    monkeypatch.setattr(httpx, "post", post)
    path = N + "/" + c.post(N + "/upload", data={"text": "Пример"}).json()["id"]
    for _ in range(4):
        if not worker.step():
            break
        with db(True) as conn:
            conn.execute("UPDATE jobs SET due=0")
    note = c.get(path).json()
    assert (
        note["status"] == "ready"
        and note["title"] == "Пример"
        and note["transcript"] == "Пример"
    )


def test_telegram_failure(c, h, calls, monkeypatch):
    assert c.put(S, json={"telegram": {"enabled": True}}).is_success

    def fail(*args):
        raise httpx.ReadTimeout("offline")

    monkeypatch.setattr(worker.telegram, "send", fail)
    path = upload(c, h)
    states = []
    for _ in range(4):
        if not worker.step():
            break
        note = c.get(path).json()
        assert not note["telegram_sent"] and note["transcript"] == "Стенограмма"
        assert c.get(path + "/audio").content == wav()
        states.append(note["status"])
        with db(True) as conn:
            conn.execute("UPDATE jobs SET due=0")
    assert len(calls) == 1
    assert states == ["ready"] * len(states) and states


@param("stage", ["llm", "all"])
def test_reprocess(c, h, calls, stage):
    assert c.put(S, json={"llm": {"provider": "openai_compatible"}}).is_success
    path = upload(c, h) + "/reprocess"
    assert c.post(path, json={"stage": "llm"}).status_code == 409
    assert worker.step()
    calls.clear()
    assert c.post(path, json={"stage": stage}).status_code == 202
    with db(True) as conn:
        conn.execute("UPDATE jobs SET running=1")
    assert c.post(path, json={"stage": "all"}).status_code == 409
    worker.recover()
    assert worker.step()
    assert [url.split("/")[-1] for url, _ in calls] == (
        ["transcriptions"] if stage == "all" else []
    ) + ["completions"]


@param(
    "section,key", [("asr", "api_key"), ("llm", "api_key"), ("telegram", "bot_token")]
)
def test_secret_lifecycle(c, section, key):
    secret = "synthetic-" + section + "-fixture"
    for patch, expected in [
        ({key: secret}, secret),
        ({key: ""}, secret),
        ({"clear_" + key: True}, ""),
    ]:
        result = c.put(S, json={section: patch})
        assert result.status_code == 200
        assert settings()[section][key] == expected
        for response in (result, c.get(S)):
            assert secret not in response.text
            obj = response.json()[section]
            assert key not in obj and obj["has_" + key] == bool(expected)


@param(
    "patch",
    [
        {"timezone": "No/SuchZone"},
        {"asr": {"provider": "unknown"}},
        {"llm": {"provider": "unknown"}},
    ],
)
def test_settings_rollback(c, patch):
    before = c.get(S).json()
    assert (
        c.put(S, json={"public_url": "https://qa.example"} | patch).status_code == 422
    )
    assert c.get(S).json() == before


def test_preview_and_filters(c):
    first = c.post(N + "/upload", data={"text": "Слово   для\nпоиска"}).json()["id"]
    assert worker.step()
    assert c.patch(N + "/" + first, json={"tags": ["метка"]}).is_success
    second = c.post(N + "/upload", data={"text": "Другое"}).json()["id"]
    for params, ids in [
        ({"q": "сЛоВо"}, [first]),
        ({"tag": "метка"}, [first]),
        ({"tag": "мет"}, []),
        ({"status": "queued"}, [second]),
        ({"q": "слово", "status": "queued"}, []),
    ]:
        result = c.get(N, params=params).json()
        assert result["total"] == len(ids) and [x["id"] for x in result["items"]] == ids
    item = c.get(N, params={"status": "ready"}).json()["items"][0]
    assert not item["summary"] and item["preview"] == "Слово для поиска"
    assert c.patch(N + "/" + first, json={"summary": "Итог"}).is_success
    assert c.get(N, params={"status": "ready"}).json()["items"][0]["preview"] == "Итог"


@param("count", [0, 2])
def test_export(c, count):
    title = '../Кириллица: "ёж" # / ? *'
    for i in range(count):
        assert (
            c.post(
                N + "/upload", data={"title": title, "text": f"Текст {i}"}
            ).status_code
            == 202
        )
        assert worker.step()
    with zipfile.ZipFile(io.BytesIO(c.get(U + "/export.zip").content)) as archive:
        assert len(set(archive.namelist())) == len(archive.namelist()) == count
        for name in archive.namelist():
            assert "/" not in name and ".." not in name and name.endswith(".md")
            md = archive.read(name).decode()
            assert yaml.safe_load(md.split("---")[1])["title"] == title


def test_release_apk(c):
    apk = (
        Path(__file__).resolve().parents[2]
        / "android_sync/app/build/outputs/apk/release/app-release.apk"
    )
    if not apk.is_file():
        pytest.skip("Requires a local Android release build")
    data = apk.read_bytes()
    info = c.get(U + "/downloads").json()["android_apk"]
    assert info["available"] and info["size_bytes"] == len(data)
    assert info["sha256"] == hashlib.sha256(data).hexdigest()
    assert info["download_url"] == U + "/downloads/android.apk"
    result = c.get(info["download_url"])
    assert result.status_code == 200 and result.content == data
    assert result.headers["cache-control"] == "no-store"
    with zipfile.ZipFile(io.BytesIO(result.content)) as archive:
        assert "AndroidManifest.xml" in archive.namelist() and archive.testzip() is None


def test_filename_timestamp_is_utc(c, h, monkeypatch):
    monkeypatch.setenv("KUNGUR_TIMEZONE", "Europe/Moscow")
    res = c.post(
        "/ingest",
        headers=h | {"X-Filename": "20261224_173000_NOTE.wav"},
        content=wav(),
    )
    assert res.status_code == 202
    assert c.get(N + "/" + res.json()["id"]).json()["recorded_at"] == "2026-12-24T17:30:00Z"


def test_retry_requires_ingest_scope(c, h):
    note_id = c.post("/ingest", headers=h, content=wav()).json()["id"]
    reader = pat(c, scopes=["status:read"])
    assert c.get(f"{V}/{note_id}", headers=reader).status_code == 404
    assert c.post(f"{V}/{note_id}/retry-transcription", headers=reader).status_code == 403


@param("field,length", [("username", 129), ("password", 257)])
def test_credentials_max_length(client, field, length):
    client.headers.update(CSRF)
    payload = ACCOUNT | {field: "a" * length}
    assert client.post(U + "/auth/setup", json=payload).status_code == 422


def test_security_headers(client):
    res = client.get("/health")
    assert res.status_code == 200
    assert res.headers["x-content-type-options"] == "nosniff"
    assert res.headers["referrer-policy"] == "no-referrer"
    assert res.headers["content-security-policy"] == "frame-ancestors 'none'"
