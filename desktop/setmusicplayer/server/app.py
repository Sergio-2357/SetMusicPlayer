"""The FastAPI app: API routes, the web page, startup and shutdown."""

from __future__ import annotations

from collections.abc import AsyncIterator, Awaitable, Callable
from contextlib import asynccontextmanager
from pathlib import Path

from fastapi import FastAPI, Request, Response
from fastapi.responses import JSONResponse
from fastapi.staticfiles import StaticFiles

from .api import router
from .container import Container

WEB_DIR = Path(__file__).resolve().parents[2] / "web"
ALLOWED_HOSTS = {"127.0.0.1", "localhost"}
SAFE_METHODS = {"GET", "HEAD", "OPTIONS"}
CLIENT_HEADER = "X-SetMusicPlayer"
"""Sent by the page with every change. Other web sites can't send a custom header
to this server without its consent, so they can't change the library."""


def create_app(container: Container) -> FastAPI:
    @asynccontextmanager
    async def lifespan(_: FastAPI) -> AsyncIterator[None]:
        container.start()
        try:
            yield
        finally:
            await container.stop()

    app = FastAPI(
        title="SetMusicPlayer", lifespan=lifespan, docs_url=None, redoc_url=None, openapi_url=None
    )
    app.state.container = container

    @app.middleware("http")
    async def local_only(
        request: Request, call_next: Callable[[Request], Awaitable[Response]]
    ) -> Response:
        host = (request.headers.get("host") or "").rsplit(":", 1)[0]
        if host not in ALLOWED_HOSTS:
            return JSONResponse({"error": "forbidden_host"}, status_code=403)
        if request.method not in SAFE_METHODS and request.headers.get(CLIENT_HEADER) != "1":
            return JSONResponse({"error": "missing_client_header"}, status_code=403)
        return await call_next(request)

    app.include_router(router(container))
    app.mount("/", StaticFiles(directory=WEB_DIR, html=True), name="web")
    return app
