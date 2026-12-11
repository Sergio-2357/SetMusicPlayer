"""Starts the server: one instance, on 127.0.0.1 only, logging to a file
(ARCHITECTURE §4.2). `start_setmusicplayer.pyw` calls `main()`."""

from __future__ import annotations

import argparse
import asyncio
import json
import logging
import logging.handlers
import os
import sys
import urllib.request
import webbrowser

import uvicorn

from .data.paths import AppPaths, default_app_dir
from .data.settings import ConfigFile
from .server.api import APP_ID
from .server.app import create_app
from .server.container import Container

log = logging.getLogger("setmusicplayer")


def setup_logging(paths: AppPaths) -> None:
    paths.logs.mkdir(parents=True, exist_ok=True)
    handler = logging.handlers.RotatingFileHandler(
        paths.logs / "app.log", maxBytes=1_000_000, backupCount=3, encoding="utf-8"
    )
    handler.setFormatter(logging.Formatter("%(asctime)s %(levelname)s %(name)s: %(message)s"))
    root = logging.getLogger()
    root.setLevel(logging.INFO)
    root.addHandler(handler)
    if sys.stderr is not None and sys.stderr.isatty():
        root.addHandler(logging.StreamHandler())


def running_instance(port: int) -> str:
    """ "ours" if SetMusicPlayer already answers on the port, "other" if something
    else does, "" if nothing listens."""
    try:
        with urllib.request.urlopen(f"http://127.0.0.1:{port}/api/ping", timeout=2) as r:
            return "ours" if json.load(r).get("app") == APP_ID else "other"
    except (OSError, ValueError):
        pass
    import socket

    with socket.socket() as s:
        s.settimeout(1)
        return "other" if s.connect_ex(("127.0.0.1", port)) == 0 else ""


def page_url(port: int) -> str:
    return f"http://localhost:{port}/"


async def serve(container: Container, port: int, open_page: bool) -> None:
    config = uvicorn.Config(
        create_app(container), host="127.0.0.1", port=port, log_config=None, access_log=False
    )
    server = uvicorn.Server(config)

    async def open_when_ready() -> None:
        while not server.started:
            await asyncio.sleep(0.1)
        log.info("serving on %s", page_url(port))
        if open_page:
            webbrowser.open(page_url(port))

    opener = asyncio.create_task(open_when_ready())
    try:
        await server.serve()
    finally:
        opener.cancel()


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="SetMusicPlayer for the PC")
    parser.add_argument("--open", action="store_true", help="open the page in the browser")
    args = parser.parse_args(argv)

    # Under pythonw there is no console: anything printed must go nowhere.
    if sys.stdout is None:
        sys.stdout = open(os.devnull, "w")  # noqa: SIM115
    if sys.stderr is None:
        sys.stderr = open(os.devnull, "w")  # noqa: SIM115

    paths = AppPaths(default_app_dir())
    paths.root.mkdir(parents=True, exist_ok=True)
    setup_logging(paths)
    port = ConfigFile(paths.config).load().port

    found = running_instance(port)
    if found == "ours":
        log.info("already running on port %d", port)
        if args.open:
            webbrowser.open(page_url(port))
        return 0
    if found == "other":
        log.error("port %d is used by another program; change it in %s", port, paths.config)
        return 1
    try:
        asyncio.run(serve(Container(paths), port, args.open))
    except Exception:
        log.exception("the server stopped")
        return 1
    return 0
