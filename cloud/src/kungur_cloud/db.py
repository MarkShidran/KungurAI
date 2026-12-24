import os
import sqlite3
import time
from contextlib import closing, contextmanager
from datetime import UTC, datetime
from pathlib import Path

from dotenv import load_dotenv

load_dotenv(".env")


def root():
    return Path(os.getenv("KUNGUR_DATA_DIR", "data")).resolve()


def iso(t=None):
    return (
        datetime.fromtimestamp(time.time() if t is None else t, UTC)
        .isoformat(timespec="seconds")
        .replace("+00:00", "Z")
    )


@contextmanager
def db(write=False):
    c = sqlite3.connect(root() / "kungur.sqlite", timeout=15, isolation_level=None)
    try:
        c.row_factory = sqlite3.Row
        c.execute("PRAGMA foreign_keys=ON")
        c.execute("PRAGMA synchronous=FULL")
        c.execute("BEGIN IMMEDIATE" if write else "BEGIN")
        yield c
        c.commit()
    finally:
        c.close()


def migrate():
    (root() / "audio").mkdir(mode=0o700, parents=True, exist_ok=True)
    with closing(sqlite3.connect(root() / "kungur.sqlite", timeout=15)) as c:
        c.execute("PRAGMA journal_mode=WAL")
        c.execute("PRAGMA synchronous=FULL")
        c.execute("BEGIN IMMEDIATE")
        if c.execute("PRAGMA user_version").fetchone()[0] == 0:
            for stmt in SCHEMA.split(";"):
                c.execute(stmt)
            c.execute("PRAGMA user_version=1")
        c.commit()


SCHEMA = """
CREATE TABLE users(id INTEGER PRIMARY KEY CHECK(id=1),username TEXT,password TEXT);
CREATE TABLE sessions(hash TEXT PRIMARY KEY,expires INTEGER);
CREATE TABLE devices(id TEXT PRIMARY KEY,name TEXT,scope TEXT,created_at TEXT,last_used_at TEXT,expires INTEGER,revoked INTEGER DEFAULT 0,hash TEXT UNIQUE,client TEXT,refresh TEXT UNIQUE,refresh_exp INTEGER);
CREATE TABLE oauth_device_codes(hash TEXT PRIMARY KEY,code TEXT UNIQUE,client TEXT,name TEXT,scope TEXT,expires INTEGER,decision INTEGER DEFAULT 0,next_poll INTEGER DEFAULT 0,interval INTEGER DEFAULT 5);
CREATE TABLE notes(id TEXT PRIMARY KEY,device_id TEXT,input_type TEXT,title TEXT,summary TEXT DEFAULT '',tags TEXT DEFAULT '[]',action_items TEXT DEFAULT '[]',transcript TEXT,status TEXT DEFAULT 'queued',created_at TEXT,recorded_at TEXT,duration_sec REAL DEFAULT 0,error_message TEXT,audio TEXT,sha TEXT,size INTEGER,intent TEXT,meeting_id TEXT,expected INTEGER,speakers INTEGER,asr_provider TEXT,asr_model TEXT,llm_provider TEXT,llm_model TEXT,telegram_sent INTEGER DEFAULT 0,markdown_exported INTEGER DEFAULT 0,UNIQUE(device_id,meeting_id));
CREATE UNIQUE INDEX dedup ON notes(device_id,sha) WHERE input_type='note';
CREATE TABLE segments(device_id TEXT,meeting_id TEXT,segment_index INTEGER,sha TEXT,audio TEXT,PRIMARY KEY(device_id,meeting_id,segment_index),FOREIGN KEY(device_id,meeting_id) REFERENCES notes(device_id,meeting_id) ON DELETE CASCADE);
CREATE TABLE jobs(note_id TEXT PRIMARY KEY REFERENCES notes ON DELETE CASCADE,stage TEXT,attempt INTEGER DEFAULT 0,due REAL DEFAULT 0,running INTEGER DEFAULT 0);
CREATE TABLE idempotency_keys(device_id TEXT,key TEXT,note_id TEXT REFERENCES notes ON DELETE CASCADE,sha TEXT,intent TEXT,PRIMARY KEY(device_id,key));
CREATE TABLE app_settings(key TEXT PRIMARY KEY,value TEXT)
"""
