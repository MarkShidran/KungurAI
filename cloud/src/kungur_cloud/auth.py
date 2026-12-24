import hashlib
import hmac
import secrets
import threading
import time

from fastapi import HTTPException, Request

from .db import db, iso

SCOPES = "ingest:note ingest:text ingest:meeting status:read"
HASH_SLOTS = threading.BoundedSemaphore(2)
COOKIE = "kungur_session"
_LOGIN_LOCK = threading.Lock()
_LOGIN_FAILS: dict[str, list[float]] = {}
_LOGIN_WINDOW = 300.0
_LOGIN_MAX_FAILS = 20


def digest(s):
    return hashlib.sha256(s.encode()).hexdigest()


def password(p, salt=None):
    salt = salt or secrets.token_hex(16)
    return (
        salt
        + ":"
        + hashlib.scrypt(
            p.encode(), salt=salt.encode(), n=2**17, r=8, p=1, maxmem=256 * 1024**2
        ).hex()
    )


def current(r):
    with db() as c:
        row = c.execute(
            "SELECT username FROM users,sessions WHERE hash=? AND expires>?",
            (digest(r.cookies.get(COOKIE, "")), time.time()),
        ).fetchone()
        return row[0] if row else None


def csrf(r: Request):
    if r.method != "GET" and r.headers.get("X-Requested-With") != "KungurUI":
        raise HTTPException(403, "csrf")


def owner(r: Request):
    if not current(r):
        raise HTTPException(401, "login required")


def login(r, response, user, p, setup):
    client_ip = r.client.host if r.client else "unknown"
    now = time.time()
    if not setup:
        with _LOGIN_LOCK:
            recent = [t for t in _LOGIN_FAILS.get(client_ip, ()) if now - t < _LOGIN_WINDOW]
            if recent:
                _LOGIN_FAILS[client_ip] = recent
            else:
                _LOGIN_FAILS.pop(client_ip, None)
            if len(recent) >= _LOGIN_MAX_FAILS:
                raise HTTPException(429, "too many attempts")
    with db() as c:
        row = c.execute("SELECT * FROM users").fetchone()
    if setup and row:
        raise HTTPException(409, "already initialized")
    if setup and (len(p) < 8 or not user.strip()):
        raise HTTPException(422, "invalid credentials")
    if not HASH_SLOTS.acquire(blocking=False):
        raise HTTPException(429, "busy")
    try:
        encoded = password(p, row["password"].split(":")[0] if row else None)
    finally:
        HASH_SLOTS.release()
    if not setup and (
        not row
        or not hmac.compare_digest(encoded, row["password"])
        or user != row["username"]
    ):
        with _LOGIN_LOCK:
            recent = [t for t in _LOGIN_FAILS.get(client_ip, ()) if now - t < _LOGIN_WINDOW]
            recent.append(now)
            _LOGIN_FAILS[client_ip] = recent
        raise HTTPException(401, "invalid credentials")
    if not setup:
        with _LOGIN_LOCK:
            _LOGIN_FAILS.pop(client_ip, None)
    token = secrets.token_urlsafe(32)
    with db(True) as c:
        if (
            setup
            and not c.execute(
                "INSERT OR IGNORE INTO users VALUES(1,?,?)", (user, encoded)
            ).rowcount
        ):
            raise HTTPException(409, "already initialized")
        c.execute(
            "DELETE FROM sessions WHERE expires<=? OR hash=?",
            (time.time(), digest(r.cookies.get(COOKIE, ""))),
        )
        c.execute(
            "INSERT INTO sessions VALUES(?,?)", (digest(token), time.time() + 604800)
        )
    response.set_cookie(
        COOKIE,
        token,
        max_age=604800,
        httponly=True,
        secure=r.url.scheme == "https",
        samesite="lax",
    )
    return dict(ok=True, username=user)


def issue(c, name, scope, expires, client=None):
    token = "arc_pat_" + secrets.token_urlsafe(32)
    id = secrets.token_hex(16)
    c.execute(
        "INSERT INTO devices(id,name,scope,created_at,expires,hash,client) VALUES(?,?,?,?,?,?,?)",
        (id, name, scope, iso(), expires, digest(token), client),
    )
    return id, token


def device(r: Request):
    scheme, _, token = r.headers.get("authorization", "").partition(" ")
    if scheme.lower() != "bearer" or not token.startswith("arc_pat_"):
        raise HTTPException(401, "missing token")
    with db(True) as c:
        row = c.execute(
            "UPDATE devices SET last_used_at=? WHERE hash=? AND revoked=0 AND (expires IS NULL OR expires>?) RETURNING id,name,scope,expires",
            (iso(), digest(token), time.time()),
        ).fetchone()
        if not row:
            raise HTTPException(401, "invalid token")
        return dict(row)


def require(d, scope):
    if scope not in d["scope"].split():
        raise HTTPException(403, "insufficient scope")
    return d["id"]
