import asyncio
import re
import time

from fastapi import APIRouter, Depends, HTTPException, Request
from fastapi.responses import JSONResponse
from starlette.concurrency import run_in_threadpool

from ..auth import device, require
from ..db import db
from ..notes import LIMIT, accept, get

router = APIRouter()
SERVICE = dict(service="kungur-cloud", version="0.1.0")


@router.get("/health")
def health():
    return dict(ok=True, **SERVICE)


async def body(r):
    data = bytearray()
    async for chunk in r.stream():
        if len(data) + len(chunk) > LIMIT:
            raise HTTPException(413, "too large")
        data.extend(chunk)
    return data


def mime(r):
    return r.headers.get("content-type", "").split(";")[0].strip().lower()


@router.post("/ingest")
async def ingest(
    r: Request,
    d=Depends(device),
    title: str = "",
    speakers: int | None = None,
    wait: int = 0,
):
    h = r.headers
    mode = h.get("x-input-type", "note")
    if mode not in ("note", "text", "meeting"):
        raise HTTPException(400, "unknown mode")
    dev = require(d, "ingest:" + mode)
    meeting = None
    if mode == "meeting":
        mid = h.get("x-meeting-id", "")
        try:
            i = int(h["x-segment-index"])
            total = int(h["x-segment-total"]) if "x-segment-total" in h else None
            if h.get("x-segment-last", "").lower() in ("1", "true", "yes"):
                if total is not None and total != i + 1:
                    raise ValueError
                total = i + 1
            sp = speakers if speakers is not None else int(h.get("x-speakers", 1))
            if (
                not re.fullmatch(r"[\w.:-]{1,128}", mid)
                or mid in (".", "..")
                or not 0 <= i < 2**31
                or total is not None
                and not 1 <= total <= 2**31
                or not 1 <= sp <= 32
            ):
                raise ValueError
        except (KeyError, ValueError):
            raise HTTPException(400, "invalid meeting headers")
        meeting = (mid, i, total, sp)
        title = title or h.get("x-meeting-title", "")
    result = await run_in_threadpool(
        accept,
        dev,
        await body(r),
        mime(r),
        h.get("x-filename", ""),
        title,
        mode,
        meeting=meeting,
    )
    if meeting:
        return JSONResponse(result, 202)
    id = result[0]
    response = dict(ok=True, mode=mode, id=id, status_url="/v1/notes/" + id)
    end = time.monotonic() + 60
    while True:
        note = await run_in_threadpool(get, id)
        response["status"] = note["status"]
        if wait and note["status"] == "ready":
            return response | {k: note[k] for k in ("transcript", "summary", "title")}
        if not wait or note["status"] == "failed" or time.monotonic() >= end:
            return JSONResponse(response, 202)
        await asyncio.sleep(0.2)


@router.get("/status/{id}")
def status(id: str, d=Depends(device)):
    dev = require(d, "status:read")
    with db() as c:
        n = c.execute(
            "SELECT status,expected,error_message FROM notes WHERE device_id=? AND meeting_id=?",
            (dev, id),
        ).fetchone()
        if not n:
            raise HTTPException(404, "unknown meeting")
        count = c.execute(
            "SELECT count(*) FROM segments WHERE device_id=? AND meeting_id=?",
            (dev, id),
        ).fetchone()[0]
    state = dict(
        transcribing="running", summarizing="running", ready="done", failed="error"
    ).get(n[0], n[0])
    return dict(
        ok=True,
        meeting_id=id,
        status=state,
        buffered=count,
        expected=n[1],
        detail=n[2] or "",
    )
