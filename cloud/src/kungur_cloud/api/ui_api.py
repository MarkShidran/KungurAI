import hashlib
import json
import os
import time
from pathlib import Path
from typing import Literal

from fastapi import (
    APIRouter,
    Depends,
    Form,
    HTTPException,
    Request,
    Response,
    UploadFile,
)
from fastapi.responses import FileResponse
from pydantic import BaseModel, Field

from .. import auth, notes
from ..config import masked, settings
from ..db import db, iso, root
from ..delivery import markdown, telegram
from ..providers import ProviderConfigurationError, asr, llm

router = APIRouter(prefix="/api/ui", dependencies=[Depends(auth.csrf)])
private = APIRouter(dependencies=[Depends(auth.owner)])


class Credentials(BaseModel):
    username: str = Field(max_length=128)
    password: str = Field(max_length=256)


@router.get("/auth/status")
def status(r: Request):
    user = auth.current(r)
    with db() as c:
        initialized = bool(c.execute("SELECT 1 FROM users").fetchone())
    return dict(initialized=initialized, authenticated=bool(user), username=user)


@router.post("/auth/setup")
@router.post("/auth/login")
def login(r: Request, response: Response, p: Credentials):
    return auth.login(
        r, response, p.username, p.password, r.url.path.endswith("/setup")
    )


@router.post("/auth/logout")
def logout(r: Request, response: Response):
    with db(True) as c:
        c.execute(
            "DELETE FROM sessions WHERE hash=?",
            (auth.digest(r.cookies.get(auth.COOKIE, "")),),
        )
    response.delete_cookie(auth.COOKIE)
    return dict(ok=True)


APK_NAME = "KungurAI-Sync.apk"
APP_DOWNLOADS = Path("/app/downloads")
ANDROID_OUTPUT = Path(__file__).resolve().parents[4] / "android_sync/app/build/outputs/apk"


def _find_apk() -> Path | None:
    override = os.getenv("KUNGUR_APK_PATH")
    if override and Path(override).is_file():
        return Path(override)
    for directory in (root() / "downloads", APP_DOWNLOADS):
        preferred = directory / APK_NAME
        if preferred.is_file():
            return preferred
        for path in sorted(directory.glob("*.apk")):
            if path.is_file():
                return path
    for variant in ("release", "debug"):
        path = ANDROID_OUTPUT / variant / f"app-{variant}.apk"
        if path.is_file():
            return path
    return None


@private.get("/downloads")
def downloads():
    path = _find_apk()
    info = dict(
        available=False,
        filename=APK_NAME,
        version=None,
        size_bytes=None,
        sha256=None,
        download_url="/api/ui/downloads/android.apk",
    )
    if path:
        with path.open("rb") as apk:
            info.update(
                available=True,
                version=os.getenv("KUNGUR_APK_VERSION") or None,
                size_bytes=os.fstat(apk.fileno()).st_size,
                sha256=hashlib.file_digest(apk, "sha256").hexdigest(),
            )
    return dict(android_apk=info)


@private.get("/downloads/android.apk")
def download_apk():
    path = _find_apk()
    if path is None:
        raise HTTPException(404, "APK not found")
    return FileResponse(
        path,
        media_type="application/vnd.android.package-archive",
        filename=APK_NAME,
        headers={"Cache-Control": "no-store"},
    )


@private.get("/notes")
def listing(
    q: str = "", tag: str = "", status: str = "", limit: int = 50, offset: int = 0
):
    where = " WHERE n.status!='collecting'"
    args = []
    if q:
        where += " AND contains_text(n.title||' '||n.summary||' '||coalesce(n.transcript,''))"
    if tag:
        where += " AND EXISTS (SELECT 1 FROM json_each(n.tags) WHERE value=?)"
        args.append(tag)
    if status:
        where += " AND n.status=?"
        args.append(status)
    with db() as c:
        c.create_function(
            "contains_text", 1, lambda text: q.casefold() in text.casefold()
        )
        total = c.execute("SELECT count(*) FROM notes n" + where, args).fetchone()[0]
        tags = [
            x[0]
            for x in c.execute(
                "SELECT DISTINCT value FROM notes,json_each(notes.tags) ORDER BY value"
            )
        ]
        items = [
            notes.detail(n, True)
            for n in c.execute(
                notes.SELECT + where + " ORDER BY n.rowid DESC LIMIT ? OFFSET ?",
                (*args, max(0, limit), max(0, offset)),
            )
        ]
    return dict(total=total, tags=tags, items=items)


@private.post("/notes/upload", status_code=202)
def upload(file: UploadFile | None = None, text: str = Form(""), title: str = Form("")):
    if bool(file) == bool(text):
        raise HTTPException(400, "provide file or text")
    if file:
        id, _ = notes.accept(
            "web",
            file.file.read(notes.LIMIT + 1),
            file.content_type,
            file.filename or "",
            title,
        )
    else:
        id, _ = notes.accept("web", text.encode(), "text/plain", "", title, "text")
    return notes.detail(notes.get(id))


@private.get("/notes/{id}")
def read(id: str):
    return notes.detail(notes.get(id))


class Action(BaseModel):
    text: str
    done: bool = False


class Patch(BaseModel):
    title: str | None = None
    summary: str | None = None
    transcript: str | None = None
    tags: list[str] | None = None
    action_items: list[Action] | None = None


def idle(c, id):
    if c.execute("SELECT 1 FROM jobs WHERE note_id=? AND running", (id,)).fetchone():
        raise HTTPException(409, "busy")


@private.patch("/notes/{id}")
def patch(id: str, p: Patch):
    fields = p.model_dump(exclude_none=True)
    with db(True) as c:
        idle(c, id)
        for k, v in fields.items():
            c.execute(
                f"UPDATE notes SET {k}=?,markdown_exported=0 WHERE id=?",
                (json.dumps(v, ensure_ascii=False) if isinstance(v, list) else v, id),
            )
    n = read(id)
    cfg = settings()["markdown_export"]
    if fields and cfg["enabled"] and n["status"] == "ready":
        markdown.export(cfg, n)
        with db(True) as c:
            c.execute("UPDATE notes SET markdown_exported=1 WHERE id=?", (id,))
    return read(id)


@private.delete("/notes/{id}")
def delete(id: str):
    n = notes.get(id)
    with db(True) as c:
        idle(c, id)
        paths = [
            s[0]
            for s in c.execute(
                "SELECT audio FROM segments WHERE device_id=? AND meeting_id=?",
                (n["device_id"], n["meeting_id"]),
            )
        ]
        c.execute("DELETE FROM notes WHERE id=?", (id,))
    for path in paths + [n["audio"]]:
        if path:
            Path(path).unlink(missing_ok=True)
    if n["markdown_exported"]:
        (Path(settings()["markdown_export"]["export_dir"]) / (id + ".md")).unlink(
            missing_ok=True
        )
    return dict(ok=True)


class Reprocess(BaseModel):
    stage: Literal["all", "llm"] = "all"


@private.post("/notes/{id}/reprocess", status_code=202)
def retry(id: str, p: Reprocess):
    if p.stage == "llm" and notes.get(id)["transcript"] is None:
        raise HTTPException(409, "no transcript")
    with db(True) as c:
        notes.queue(c, id, p.stage)
    return dict(ok=True, status="queued")


@private.get("/notes/{id}/audio")
def audio(id: str):
    return notes.audio(notes.get(id))


def attachment(name, data, mime):
    return Response(
        data,
        media_type=mime,
        headers={"Content-Disposition": f'attachment; filename="{name}"'},
    )


@private.get("/notes/{id}/markdown")
def download(id: str):
    return attachment(id + ".md", markdown.render(read(id)), "text/markdown")


@private.get("/export.zip")
def archive():
    with db() as c:
        data = markdown.archive(
            notes.detail(row)
            for row in c.execute(notes.SELECT + "WHERE n.status!='collecting'")
        )
    return attachment("export.zip", data, "application/zip")


def device_info(d):
    return dict(
        id=d["id"],
        name=d["name"],
        scopes=d["scope"].split(),
        created_at=d["created_at"],
        last_used_at=d["last_used_at"],
        expires_at=iso(d["expires"]) if d["expires"] else None,
        revoked=bool(d["revoked"]),
    )


@private.get("/devices")
def devices():
    with db() as c:
        return dict(items=[device_info(d) for d in c.execute("SELECT * FROM devices")])


class Name(BaseModel):
    name: str = Field(min_length=1, max_length=256)


class Device(Name):
    scopes: list[str] = auth.SCOPES.split()
    expires_days: int | None = Field(default=None, ge=1, le=36500)


@private.post("/devices", status_code=201)
def create(p: Device):
    if not p.scopes or not set(p.scopes) <= set(auth.SCOPES.split()):
        raise HTTPException(422, "invalid scope")
    with db(True) as c:
        id, token = auth.issue(
            c,
            p.name,
            " ".join(p.scopes),
            int(time.time()) + 86400 * p.expires_days if p.expires_days else None,
        )
        info = device_info(
            c.execute("SELECT * FROM devices WHERE id=?", (id,)).fetchone()
        )
    snippet = dict(
        wifi=[dict(ssid="YOUR_2_4_GHZ_WIFI", password="YOUR_PASSWORD")],
        server_url=settings()["public_url"].rstrip("/"),
        api_key=token,
        tz_offset_min=180,
        max_note_minutes=15,
        sound=True,
        led_brightness=40,
        sync_after_record=True,
        sync_hours=[],
        ble_enabled=True,
    )
    return dict(device=info, token=token, config_snippet=snippet)


@private.patch("/devices/{id}")
def rename(id: str, p: Name):
    with db(True) as c:
        if not c.execute("UPDATE devices SET name=? WHERE id=?", (p.name, id)).rowcount:
            raise HTTPException(404, "unknown device")
    return dict(ok=True)


@private.delete("/devices/{id}")
def revoke(id: str):
    with db(True) as c:
        if not c.execute("UPDATE devices SET revoked=1 WHERE id=?", (id,)).rowcount:
            raise HTTPException(404, "unknown device")
    return dict(ok=True)


@private.get("/settings")
def show():
    return masked(settings())


@private.put("/settings")
def update(p: dict):
    return masked(settings(p))


@private.post("/settings/test-{kind}")
def check(kind: Literal["asr", "llm", "telegram"]):
    cfg = settings()[kind]
    extra = {"reply": None} if kind == "llm" else {}
    try:
        if kind == "asr":
            asr.test(cfg)
        elif kind == "llm":
            if cfg["provider"] == "disabled":
                return dict(ok=False, detail="LLM disabled", reply=None)
            reply = llm.complete(cfg, "Hello")
            extra["reply"] = (
                reply.replace(cfg["api_key"], "***") if cfg["api_key"] else reply
            )
        else:
            telegram.send(cfg, dict(title="KungurAI", summary="Test", transcript=""))
        return dict(ok=True, detail="OK", **extra)
    except Exception as e:
        return dict(
            ok=False,
            detail=str(e)
            if isinstance(e, ProviderConfigurationError)
            else type(e).__name__,
            **extra,
        )


router.include_router(private)
