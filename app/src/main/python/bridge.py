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


class _Run:
    """State of one start/stop cycle, so an old run never touches a new one."""

    def __init__(self, previous):
        self.previous = previous
        self.loop = self.task = self.server = None
        self.stop_requested = False
        self.ready = False
        self.closed = threading.Event()  # set once the ports are free


_run_state = None


class _Buffer:
    def __init__(self, run):
        self.run = run

    def write(self, text):
        if "HTTP proxy listening" in text and not self.run.stop_requested:
            self.run.ready = True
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
    return _run_state is not None and _run_state.ready


def prepare():
    """Create a new run. Call before launching the start() thread."""
    global _run_state
    _run_state = _Run(_run_state)
    _LOG.clear()
    return _run_state


def start(run, config_json, files_dir, cache_dir):
    """Run the proxy. Blocks until stop() is called or startup fails."""
    loop = asyncio.new_event_loop()
    try:
        # Give the previous run a moment to release the ports.
        if run.previous is not None:
            run.previous.closed.wait(3)
            run.previous = None
        _set_paths(files_dir, cache_dir)
        config = json.loads(config_json)
        config.update(mode="apps_script", listen_host="127.0.0.1",
                      lan_sharing=False, socks5_enabled=True)
        config.setdefault("http_port", 8085)
        config.setdefault("socks5_port", 1080)
        configure_logging(config.get("log_level", "INFO"), stream=_Buffer(run))
        asyncio.set_event_loop(loop)
        run.task = loop.create_task(_serve(run, config))
        run.loop = loop
        if run.stop_requested:
            run.task.cancel()
        loop.run_until_complete(run.task)
    except asyncio.CancelledError:
        pass
    except BaseException as exc:  # includes SystemExit from the proxy code
        logging.getLogger("Main").error("Proxy stopped: %r", exc)
        raise RuntimeError(str(exc)) from None
    finally:
        run.ready = False
        run.loop = None
        _discard(loop)
        run.closed.set()
        if run is _run_state:
            _LOG.append("Stopped.")


async def _serve(run, config):
    from proxy.proxy_server import ProxyServer

    server = warm = serving = None
    try:
        with _lock:  # "save CA" must not create a second CA meanwhile
            server = run.server = ProxyServer(config)
        # Open the ports at once; warm up the relay in the background.
        server._warmup_before_listen = False
        warm = asyncio.create_task(server.fronter._warm_pool())
        # A separate task: cancelling it can wait on open connections, and
        # those are only dropped by server.stop() below.
        serving = asyncio.create_task(server.start())
        await asyncio.wait({serving})
        serving.result()
    finally:
        if server is not None:
            _close_listeners(server)
            run.closed.set()
            pending = [asyncio.create_task(server.stop())]
            for task in (serving, warm):
                if task is not None:
                    task.cancel()
                    pending.append(task)
            # Never let a stuck connection hold up the shutdown.
            await asyncio.wait(pending, timeout=1)


def _close_listeners(server):
    for srv in list(server._servers):
        with contextlib.suppress(Exception):
            srv.close()


def _discard(loop):
    """Cancel what is left, then close the loop without waiting on stragglers."""
    with contextlib.suppress(Exception):
        tasks = asyncio.all_tasks(loop)
        for task in tasks:
            task.cancel()
        if tasks:
            loop.run_until_complete(asyncio.wait(tasks, timeout=0.5))
    loop.close()


def stop():
    """Request a stop and return immediately."""
    run = _run_state
    if run is None or run.stop_requested:
        return
    run.stop_requested = True
    run.ready = False
    loop = run.loop
    if loop is None:
        return

    def kill():
        if run.server is not None:
            _close_listeners(run.server)
        run.task.cancel()

    with contextlib.suppress(RuntimeError):
        loop.call_soon_threadsafe(kill)


def scan(front_domain):
    from core.google_ip_scanner import scan_sync

    out = io.StringIO()
    with contextlib.redirect_stdout(out):
        scan_sync(front_domain)
    _LOG.extend(out.getvalue().splitlines())
