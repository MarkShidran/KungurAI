import html
import secrets
import time

from fastapi import APIRouter, Depends, HTTPException, Request
from fastapi.responses import HTMLResponse, JSONResponse

from ..auth import SCOPES, csrf, current, device, digest, issue, owner
from ..config import settings
from ..db import db

router = APIRouter()
GRANT = "urn:ietf:params:oauth:grant-type:device_code"


async def params(r: Request):
    try:
        p = (
            await r.json()
            if "application/json" in r.headers.get("content-type", "")
            else dict(await r.form())
        )
        if not isinstance(p, dict) or not all(isinstance(v, str) for v in p.values()):
            raise ValueError
        return p
    except ValueError:
        raise HTTPException(400, "invalid request")


def error(code):
    return JSONResponse({"error": code}, 400)


@router.get("/oauth/me")
def me(d=Depends(device)):
    return d


@router.post("/oauth/device/code")
def start(p=Depends(params)):
    client = p.get("client_id")
    if not client:
        return error("invalid_client")
    scope = p.get("scope") or SCOPES
    if not scope.strip() or not set(scope.split()) <= set(SCOPES.split()):
        return error("invalid_scope")
    uri = settings()["public_url"].rstrip("/") + "/oauth/verify"
    token = secrets.token_urlsafe(32)
    code = "-".join(secrets.token_hex(2).upper() for _ in range(2))
    with db(True) as c:
        c.execute("DELETE FROM oauth_device_codes WHERE expires<=?", (time.time(),))
        c.execute(
            "INSERT INTO oauth_device_codes(hash,code,client,name,scope,expires) VALUES(?,?,?,?,?,?)",
            (
                digest(token),
                code,
                client,
                p.get("device_name") or client,
                scope,
                time.time() + 600,
            ),
        )
    return dict(
        device_code=token,
        user_code=code,
        verification_uri=uri,
        verification_uri_complete=uri + "?user_code=" + code,
        expires_in=600,
        interval=5,
    )


@router.get("/oauth/verify", response_class=HTMLResponse)
def verify(r: Request, user_code: str = ""):
    if not current(r):
        return '<a href="/">Войдите как владелец, затем вернитесь к подтверждению</a>'
    if not user_code:
        return '<form>Код устройства <input name="user_code"><button>Проверить</button></form>'
    with db() as c:
        row = c.execute(
            "SELECT * FROM oauth_device_codes WHERE code=? AND expires>? AND decision=0",
            (user_code.upper(), time.time()),
        ).fetchone()
    if not row:
        raise HTTPException(404, "invalid code")
    return HTMLResponse(
        """<meta charset=utf-8><p>Сверьте код на своём устройстве. Подтвердите доступ только если сами начали подключение.</p>
    <pre>%s</pre><button onclick="decide(true)">Разрешить</button> <button onclick="decide(false)">Отклонить</button>
    <script>async function decide(approve){
    const res=await fetch('/api/ui/oauth/approve',{method:'POST',headers:{'Content-Type':'application/json','X-Requested-With':'KungurUI'},
    body:JSON.stringify({user_code:'%s',approve})});document.body.textContent=res.ok?'Готово':'Ошибка'}</script>"""
        % (
            html.escape("\n".join(row[k] for k in ("name", "client", "scope", "code"))),
            row["code"],
        ),
        headers={"X-Frame-Options": "DENY", "Cache-Control": "no-store"},
    )


@router.post("/api/ui/oauth/approve", dependencies=[Depends(csrf), Depends(owner)])
def approve(p: dict):
    with db(True) as c:
        if not c.execute(
            "UPDATE oauth_device_codes SET decision=? WHERE code=? AND decision=0 AND expires>?",
            (
                1 if p.get("approve") is True else -1,
                str(p.get("user_code", "")).upper(),
                time.time(),
            ),
        ).rowcount:
            raise HTTPException(404, "invalid code")
    return {"ok": True}


@router.post("/oauth/token")
def exchange(p=Depends(params)):
    client = p.get("client_id")
    now = int(time.time())
    with db(True) as c:
        if p.get("grant_type") == GRANT:
            key = digest(p.get("device_code", ""))
            row = c.execute(
                "SELECT * FROM oauth_device_codes WHERE hash=? AND client=?",
                (key, client),
            ).fetchone()
            if not row:
                return error("invalid_grant")
            if row["expires"] <= now:
                return error("expired_token")
            if row["decision"] < 0:
                return error("access_denied")
            if now < row["next_poll"] or not row["decision"]:
                fast = now < row["next_poll"]
                interval = row["interval"] + 5 * fast
                c.execute(
                    "UPDATE oauth_device_codes SET next_poll=?,interval=? WHERE hash=?",
                    (now + interval, interval, key),
                )
                return error("slow_down" if fast else "authorization_pending")
            c.execute("DELETE FROM oauth_device_codes WHERE hash=?", (key,))
            id, access = issue(c, row["name"], row["scope"], now + 3600, client)
        elif p.get("grant_type") == "refresh_token":
            row = c.execute(
                "SELECT * FROM devices WHERE refresh=? AND client=? AND refresh_exp>? AND revoked=0",
                (digest(p.get("refresh_token", "")), client, now),
            ).fetchone()
            if not row:
                return error("invalid_grant")
            id = row["id"]
            access = "arc_pat_" + secrets.token_urlsafe(32)
        else:
            return error("unsupported_grant_type")
        refresh = secrets.token_urlsafe(48)
        c.execute(
            "UPDATE devices SET hash=?,expires=?,refresh=?,refresh_exp=? WHERE id=?",
            (digest(access), now + 3600, digest(refresh), now + 7776000, id),
        )
    return JSONResponse(
        dict(
            access_token=access,
            refresh_token=refresh,
            token_type="Bearer",
            expires_in=3600,
            refresh_expires_in=7776000,
            scope=row["scope"],
            device_id=id,
        ),
        headers={"Cache-Control": "no-store", "Pragma": "no-cache"},
    )


@router.post("/oauth/revoke")
def revoke(p=Depends(params)):
    key = digest(p.get("token", ""))
    with db(True) as c:
        c.execute(
            "UPDATE devices SET revoked=1 WHERE (hash=? OR refresh=?) AND (client IS NULL OR client=?)",
            (key, key, p.get("client_id")),
        )
    return {}
