import os
import threading
from contextlib import asynccontextmanager
from pathlib import Path

from fastapi import FastAPI, HTTPException
from fastapi.exceptions import RequestValidationError
from fastapi.responses import FileResponse, HTMLResponse, JSONResponse
from starlette.exceptions import HTTPException as HTTPError

from . import worker
from .api import ingest, notes_v1, oauth, ui_api
from .db import migrate


@asynccontextmanager
async def lifespan(app):
    migrate()
    stop = threading.Event()
    thread = None
    if os.getenv("KUNGUR_EMBEDDED_WORKER", "").lower() == "true":
        thread = threading.Thread(target=worker.run, args=(stop,), daemon=True)
        thread.start()
    try:
        yield
    finally:
        stop.set()
        if thread:
            thread.join(3)


app = FastAPI(lifespan=lifespan, docs_url=None, redoc_url=None)


@app.middleware("http")
async def security_headers(request, call_next):
    response = await call_next(request)
    response.headers.setdefault("X-Content-Type-Options", "nosniff")
    response.headers.setdefault("Referrer-Policy", "no-referrer")
    response.headers.setdefault("Content-Security-Policy", "frame-ancestors 'none'")
    return response


for module in (ingest, notes_v1, oauth, ui_api):
    app.include_router(module.router)


@app.exception_handler(HTTPError)
@app.exception_handler(RequestValidationError)
@app.exception_handler(Exception)
async def error(request, exc):
    if isinstance(exc, HTTPError):
        code, msg = exc.status_code, exc.detail
    elif isinstance(exc, RequestValidationError):
        code, msg = 422, "invalid request"
    else:
        code, msg = 500, "internal error"
    return JSONResponse(dict(ok=False, error=msg), code)


DIST = Path(os.getenv("KUNGUR_WEB_DIR", "web/dist")).resolve()


@app.get("/{path:path}", include_in_schema=False)
def spa(path: str):
    if path.split("/")[0] in ("api", "v1", "oauth", "status", "ingest", "health"):
        raise HTTPException(404, "unknown endpoint")
    target = (DIST / path).resolve()
    if target.is_relative_to(DIST) and target.is_file():
        return FileResponse(target)
    if (DIST / "index.html").is_file():
        return FileResponse(DIST / "index.html")
    return HTMLResponse(
        "<meta charset=utf-8><h1>KungurAI</h1>API работает. Соберите web/dist с помощью npm run build."
    )
