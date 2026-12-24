import hashlib
import json
import os
import re
import secrets
from datetime import UTC, datetime

from fastapi import HTTPException
from fastapi.responses import FileResponse

from .db import db, iso, root

LIMIT = 33554432
TYPES = dict(
    wav="wav",
    ogg="ogg",
    opus="opus",
    mp3="mpeg",
    m4a="mp4",
    mp4="mp4",
    aac="aac",
    webm="webm",
    flac="flac",
)
MIME = (
    {"audio/" + v: k for k, v in TYPES.items()}
    | {"audio/" + k: k for k in TYPES}
    | {
        "audio/x-wav": "wav",
        "audio/wave": "wav",
        "audio/x-m4a": "m4a",
        "audio/x-flac": "flac",
    }
)
SELECT = """SELECT n.*,coalesce(d.name,'Web') device_name FROM notes n LEFT JOIN devices d ON n.device_id=d.id """


def get(id, device=None):
    with db() as c:
        row = c.execute(SELECT + "WHERE n.id=?", (id,)).fetchone()
    if not row or device and device != row["device_id"]:
        raise HTTPException(404, "note not found")
    return dict(row)


def detail(n, summary=False):
    keys = "id title summary status input_type duration_sec created_at recorded_at device_name error_message"
    result = {k: n[k] for k in keys.split()}
    result.update(
        tags=json.loads(n["tags"]),
        has_audio=bool(n["audio"]),
        preview=" ".join((n["summary"] or n["transcript"] or "").split())[:180],
    )
    if not summary:
        base = "/api/ui/notes/" + n["id"]
        result.update(
            {
                k: n[k]
                for k in "transcript asr_provider asr_model llm_provider llm_model".split()
            }
        )
        result.update(
            action_items=json.loads(n["action_items"]),
            telegram_sent=bool(n["telegram_sent"]),
            markdown_exported=bool(n["markdown_exported"]),
            audio_url=base + "/audio" if n["audio"] else None,
            markdown_url=base + "/markdown",
        )
    return result


def audio(n):
    if not n["audio"] or not os.path.isfile(n["audio"]):
        raise HTTPException(404, "no audio")
    return FileResponse(
        n["audio"], media_type="audio/" + TYPES[n["audio"].rsplit(".", 1)[1]]
    )


def queue(c, id, stage="all"):
    if not c.execute(
        "UPDATE notes SET status='queued',error_message=NULL WHERE id=? AND status!='collecting'",
        (id,),
    ).rowcount:
        raise HTTPException(404, "note unavailable")
    if c.execute("SELECT 1 FROM jobs WHERE note_id=? AND running", (id,)).fetchone():
        raise HTTPException(409, "busy")
    c.execute("INSERT OR REPLACE INTO jobs(note_id,stage) VALUES(?,?)", (id, stage))


def save(data, ext):
    path = root() / "audio" / (secrets.token_hex(16) + "." + ext)
    with path.open("xb") as f:
        f.write(data)
        f.flush()
        os.fsync(f.fileno())
    fd = os.open(path.parent, os.O_RDONLY)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)
    return str(path)


def accept(
    dev,
    data,
    mime,
    filename="",
    title="",
    mode="note",
    key=None,
    checksum=None,
    intent="command",
    meeting=None,
):
    if not data:
        raise HTTPException(400, "empty body")
    if len(data) > LIMIT:
        raise HTTPException(413, "too large")
    sha = hashlib.sha256(data).hexdigest()
    if checksum is not None and checksum.lower() != sha:
        raise HTTPException(422, "checksum mismatch")
    ext = filename.lower().rpartition(".")[2] if "." in filename else ""
    if ext not in TYPES:
        ext = MIME.get(mime)
    transcript = None
    if mode == "text":
        if mime not in ("application/json", "text/plain", ""):
            raise HTTPException(415, "expected text")
        try:
            transcript = data.decode()
            if mime == "application/json":
                transcript = json.loads(transcript)["text"]
            if not isinstance(transcript, str) or not transcript.strip():
                raise ValueError
        except (ValueError, TypeError, KeyError):
            raise HTTPException(400, "invalid text")
    elif not ext:
        raise HTTPException(415, "unsupported audio")
    recorded = iso()
    if m := re.search(r"\d{8}_\d{6}", filename):
        try:
            recorded = iso(
                datetime.strptime(m[0], "%Y%m%d_%H%M%S")
                .replace(tzinfo=UTC)
                .timestamp()
            )
        except ValueError:
            pass
    with db(True) as c:
        if meeting:
            return segment(c, dev, meeting, sha, data, ext, title, recorded)
        if key:
            old = c.execute(
                "SELECT * FROM idempotency_keys WHERE device_id=? AND key=?", (dev, key)
            ).fetchone()
            if old:
                if old["sha"] != sha:
                    raise HTTPException(409, "key conflict")
                return old["note_id"], old["intent"]
        old = (
            c.execute(
                "SELECT id FROM notes WHERE device_id=? AND sha=? AND input_type='note'",
                (dev, sha),
            ).fetchone()
            if mode == "note"
            else None
        )
        saved_path = None
        try:
            if old:
                id = old[0]
            else:
                id = secrets.token_hex(16)
                saved_path = save(data, ext) if mode != "text" else None
                c.execute(
                    "INSERT INTO notes(id,device_id,input_type,title,created_at,recorded_at,transcript,audio,sha,size,intent) VALUES(?,?,?,?,?,?,?,?,?,?,?)",
                    (
                        id,
                        dev,
                        mode,
                        title,
                        iso(),
                        recorded,
                        transcript,
                        saved_path,
                        sha,
                        len(data),
                        intent,
                    ),
                )
                queue(c, id)
            if key:
                c.execute(
                    "INSERT INTO idempotency_keys VALUES(?,?,?,?,?)",
                    (dev, key, id, sha, intent),
                )
        except Exception:
            if saved_path:
                try:
                    os.unlink(saved_path)
                except OSError:
                    pass
            raise
        return id, intent


def segment(c, dev, meeting, sha, data, ext, title, recorded):
    mid, index, total, speakers = meeting
    if index < 0 or (total is not None and total <= 0):
        raise HTTPException(400, "invalid segment")
    pair = (dev, mid)
    row = c.execute(
        "SELECT * FROM notes WHERE device_id=? AND meeting_id=?", pair
    ).fetchone()
    if row and total and row["expected"] and total != row["expected"]:
        raise HTTPException(409, "total conflict")
    effective_total = total or (row["expected"] if row else None)
    if effective_total and index >= effective_total:
        raise HTTPException(409, "index exceeds total")
    if row and effective_total:
        max_idx = c.execute(
            "SELECT max(segment_index) FROM segments WHERE device_id=? AND meeting_id=?",
            pair,
        ).fetchone()[0]
        if max_idx is not None and max_idx >= effective_total:
            raise HTTPException(409, "index exceeds total")
    old = c.execute(
        "SELECT sha FROM segments WHERE device_id=? AND meeting_id=? AND segment_index=?",
        (*pair, index),
    ).fetchone()
    if old and old[0] != sha:
        raise HTTPException(409, "segment conflict")
    saved_path = None
    try:
        if not row:
            id = secrets.token_hex(16)
            c.execute(
                """INSERT INTO notes(id,device_id,input_type,meeting_id,title,created_at,recorded_at,status,speakers)
            VALUES(?,?,'meeting',?,?,?,?,'collecting',?)""",
                (id, dev, mid, title, iso(), recorded, speakers),
            )
        else:
            id = row["id"]
        total = effective_total
        if not old:
            saved_path = save(data, ext)
            c.execute(
                "INSERT INTO segments VALUES(?,?,?,?,?)",
                (*pair, index, sha, saved_path),
            )
        count, highest = c.execute(
            "SELECT count(*),max(segment_index) FROM segments WHERE device_id=? AND meeting_id=?",
            pair,
        ).fetchone()
        if total and highest >= total:
            raise HTTPException(409, "index exceeds total")
        c.execute(
            "UPDATE notes SET expected=?,recorded_at=CASE WHEN ?=0 THEN ? ELSE recorded_at END,title=CASE WHEN title='' THEN ? ELSE title END WHERE id=? AND status='collecting'",
            (total, index, recorded, title, id),
        )
        if count == total and (not row or row["status"] == "collecting"):
            c.execute("UPDATE notes SET status='queued' WHERE id=?", (id,))
            queue(c, id)
    except Exception:
        if saved_path:
            try:
                os.unlink(saved_path)
            except OSError:
                pass
        raise
    return dict(
        ok=True,
        mode="meeting",
        meeting_id=mid,
        segment_index=index,
        buffered=count,
        expected=total,
        status_url="/status/" + mid,
    )
