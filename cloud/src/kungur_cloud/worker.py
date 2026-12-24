import fcntl
import json
import logging
import os
import threading
import time

from .config import settings
from .db import db, migrate, root
from .delivery import markdown, telegram
from .notes import detail, get
from .providers import ProviderConfigurationError, asr, llm


def checkpoint(id, stage, **fields):
    with db(True) as c:
        sql = ",".join(k + "=?" for k in fields)
        c.execute("UPDATE notes SET " + sql + " WHERE id=?", (*fields.values(), id))
        c.execute(
            "UPDATE jobs SET stage=?, attempt=CASE WHEN stage=? THEN attempt ELSE 0 END WHERE note_id=?",
            (stage, stage, id),
        )


def process(id, stage):
    cfg = settings()
    n = get(id)
    if stage == "all" and n["input_type"] != "text":
        checkpoint(id, stage, status="transcribing")
        path = n["audio"]
        if not path:
            with db() as c:
                parts = [
                    r[0]
                    for r in c.execute(
                        "SELECT audio FROM segments WHERE device_id=? AND meeting_id=? ORDER BY segment_index",
                        (n["device_id"], n["meeting_id"]),
                    )
                ]
            path = str(root() / "audio" / (id + ".wav"))
            asr.join(parts, path + ".tmp")
            os.replace(path + ".tmp", path)
            checkpoint(id, stage, audio=path)
        text, seconds = asr.transcribe(cfg["asr"], path)
        checkpoint(
            id,
            "llm",
            transcript=text,
            duration_sec=seconds,
            asr_provider=cfg["asr"]["provider"],
            asr_model=cfg["asr"]["model"],
            status="summarizing",
        )
    if stage in ("all", "llm"):
        text = get(id)["transcript"]
        if text is None:
            raise ValueError("no transcript")
        checkpoint(id, "llm", status="summarizing")
        result = llm.parse(llm.complete(cfg["llm"], text), text)
        checkpoint(
            id,
            "delivery",
            status="ready",
            error_message=None,
            title=n["title"] or result["title"],
            summary=result["summary"],
            tags=json.dumps(result["tags"]),
            action_items=json.dumps(result["action_items"]),
            llm_provider=cfg["llm"]["provider"],
            llm_model=cfg["llm"]["model"],
            markdown_exported=0,
        )
    n = detail(get(id))
    if cfg["markdown_export"]["enabled"] and not n["markdown_exported"]:
        markdown.export(cfg["markdown_export"], n)
        checkpoint(id, "delivery", markdown_exported=1)
    if cfg["telegram"]["enabled"] and not n["telegram_sent"]:
        telegram.send(cfg["telegram"], n)
        checkpoint(id, "delivery", telegram_sent=1)
    with db(True) as c:
        c.execute(
            "UPDATE notes SET status='ready',error_message=NULL WHERE id=?", (id,)
        )
        c.execute("DELETE FROM jobs WHERE note_id=?", (id,))


def step():
    with db(True) as c:
        job = c.execute(
            "SELECT * FROM jobs WHERE due<=? AND running=0 ORDER BY due,rowid LIMIT 1",
            (time.time(),),
        ).fetchone()
        if not job:
            return False
        id = job["note_id"]
        c.execute("UPDATE jobs SET running=1 WHERE note_id=?", (id,))
    try:
        process(id, job["stage"])
    except Exception as exc:
        with db(True) as c:
            stage, attempt = c.execute(
                "SELECT stage,attempt FROM jobs WHERE note_id=?", (id,)
            ).fetchone()
            message = (
                str(exc)
                if isinstance(exc, ProviderConfigurationError)
                else stage + ": " + type(exc).__name__
            )
            failed = attempt >= 3 or isinstance(exc, ProviderConfigurationError)
            status = "ready" if stage == "delivery" else ("failed" if failed else "queued")
            c.execute(
                "UPDATE notes SET status=?,error_message=? WHERE id=?",
                (status, message, id),
            )
            if failed:
                c.execute("DELETE FROM jobs WHERE note_id=?", (id,))
            else:
                c.execute(
                    "UPDATE jobs SET running=0,attempt=attempt+1,due=? WHERE note_id=?",
                    (time.time() + 5 * 4**attempt, id),
                )
    return True


def recover():
    with db(True) as c:
        c.execute(
            "UPDATE notes SET status='queued' WHERE id IN (SELECT note_id FROM jobs WHERE running AND stage!='delivery')"
        )
        c.execute("UPDATE jobs SET running=0")


def run(stop=None):
    migrate()
    stop = stop or threading.Event()
    with (root() / "worker.lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        recover()
        while not stop.is_set():
            try:
                if not step():
                    stop.wait(0.5)
            except Exception as exc:
                logging.error("Worker: %s", type(exc).__name__)
                stop.wait(2)


if __name__ == "__main__":
    run()
