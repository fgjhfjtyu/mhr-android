"""Glue between the Android app and the unchanged proxy code."""

import asyncio
import collections
import contextlib
import io
import json
import logging
import pathlib
import tempfile
import threading

from core import adblock
from core.logging_utils import configure as configure_logging
from proxy import mitm

_LOG = collections.deque(maxlen=200)
_lock = threading.Lock()
_loop = None
_task = None
_stop_requested = False
_ready = False


class _Buffer:
    def write(self, text):
        global _ready
        if "HTTP proxy listening" in text:
            _ready = True
        for line in text.splitlines():
            if line.strip():
                _LOG.append(line)

    def flush(self):
        pass


def logs():
    return "\n".join(list(_LOG))


def _set_paths(files_dir, cache_dir):
    # The project folder is read-only inside an APK; keep data in app storage.
    base = pathlib.Path(files_dir)
    mitm.CA_DIR = str(base / "ca")
    mitm.CA_KEY_FILE = str(base / "ca" / "ca.key")
    mitm.CA_CERT_FILE = str(base / "ca" / "ca.crt")
    adblock._CACHE_DIR = base / "adblock_cache"
    tempfile.tempdir = cache_dir


def ca_cert(files_dir, cache_dir):
    """Create the CA on first use and return the certificate as text."""
    _set_paths(files_dir, cache_dir)
    with _lock:
        mitm.MITMCertManager()
        return pathlib.Path(mitm.CA_CERT_FILE).read_text()


def ready():
    """True once the local proxy is accepting connections."""
    return _ready


def prepare():
    """Clear an old stop request. Call before launching the start() thread."""
    global _stop_requested, _ready
    _stop_requested = _ready = False
    _LOG.clear()


def start(config_json, files_dir, cache_dir):
    """Run the proxy. Blocks until stop() is called or startup fails."""
    _set_paths(files_dir, cache_dir)
    config = json.loads(config_json)
    config.update(mode="apps_script", listen_host="127.0.0.1",
                  lan_sharing=False, socks5_enabled=True)
    config.setdefault("http_port", 8085)
    config.setdefault("socks5_port", 1080)
    configure_logging(config.get("log_level", "INFO"), stream=_Buffer())
    try:
        asyncio.run(_run(config))
    except asyncio.CancelledError:
        pass
    except BaseException as exc:  # includes SystemExit from the proxy code
        logging.getLogger("Main").error("Proxy stopped: %r", exc)
        raise RuntimeError(str(exc)) from None
    finally:
        global _ready
        _ready = False
        _LOG.append("Stopped.")


async def _run(config):
    global _loop, _task
    from proxy.proxy_server import ProxyServer

    _loop, _task = asyncio.get_running_loop(), asyncio.current_task()
    server = None
    try:
        if _stop_requested:
            return
        server = ProxyServer(config)
        await server.start()
    finally:
        _loop = _task = None
        if server is not None:
            await server.stop()


def stop():
    global _stop_requested
    _stop_requested = True
    loop, task = _loop, _task
    if loop is not None and task is not None:
        with contextlib.suppress(RuntimeError):
            loop.call_soon_threadsafe(task.cancel)


def scan(front_domain):
    from core.google_ip_scanner import scan_sync

    out = io.StringIO()
    with contextlib.redirect_stdout(out):
        scan_sync(front_domain)
    _LOG.extend(out.getvalue().splitlines())
