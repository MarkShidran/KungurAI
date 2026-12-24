import re

from fastapi import APIRouter, Depends, HTTPException, Request
from fastapi.responses import PlainTextResponse
from starlette.concurrency import run_in_threadpool

from ..auth import device, require
from ..db import db
from ..notes import LIMIT, accept, audio, detail, get, queue
from .ingest import SERVICE, body, mime

router = APIRouter(prefix="/v1")
FORMATS = ["audio/wav", "audio/ogg"]


@router.get("/capabilities")
def capabilities():
    return dict(
        **SERVICE,
        formats=FORMATS,
        max_upload_bytes=LIMIT,
        modes=["note", "text", "meeting"],
    )


def urls(id):
    path = "/v1/notes/" + id
    return dict(
        status_url=path, audio_url=path + "/audio", transcript_url=path + "/transcript"
    )


@router.post("/notes", status_code=202)
async def upload(r: Request, d=Depends(device)):
    dev = require(d, "ingest:note")
    h = r.headers
    key = h.get("idempotency-key", "")
    intent = h.get("x-note-intent", "command")
    if not re.fullmatch("[A-Za-z0-9][A-Za-z0-9._:-]{15,127}", key) or intent not in (
        "command",
        "capture",
    ):
        raise HTTPException(400, "invalid key or intent")
    if mime(r) not in FORMATS:
        raise HTTPException(415, "unsupported format")
    id, intent = await run_in_threadpool(
        accept,
        dev,
        await body(r),
        mime(r),
        h.get("x-filename", ""),
        key=key,
        checksum=h.get("x-content-sha256"),
        intent=intent,
    )
    n = get(id)
    return dict(
        ok=True,
        id=id,
        state="accepted",
        accepted=True,
        audio_durable=True,
        intent=intent,
        content_sha256=n["sha"],
        size_bytes=n["size"],
        **urls(id),
    )


def owned(id: str, d=Depends(device)):
    return get(id, require(d, "status:read"))


@router.get("/notes/{id}")
def read(n=Depends(owned)):
    obj = detail(n)
    state = dict(queued="accepted", ready="completed", failed="failed").get(
        n["status"], "processing"
    )
    return dict(
        ok=True,
        state=state,
        **urls(n["id"]),
        **{
            k: obj[k]
            for k in ("id", "transcript", "summary", "title", "tags", "action_items")
        },
    )


@router.get("/notes/{id}/audio")
def stream(n=Depends(owned)):
    return audio(n)


@router.get("/notes/{id}/transcript")
def transcript(n=Depends(owned)):
    if n["transcript"] is None:
        raise HTTPException(404, "not ready")
    return PlainTextResponse(n["transcript"])


@router.post("/notes/{id}/retry-transcription", status_code=202)
def retry(id: str, d=Depends(device)):
    n = get(id, require(d, "ingest:note"))
    with db(True) as c:
        queue(c, n["id"])
    return dict(ok=True, status="queued")
