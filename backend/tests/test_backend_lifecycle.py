import asyncio
import os
import subprocess
import sys
import threading

import httpx
from fastapi.testclient import TestClient

from app.api import backup as backup_api
from app.main import create_app
from app.notifications import BarkNotifier


def test_create_app_import_is_lazy():
    env = dict(os.environ, FLAME_SECRET_KEY="invalid", PYTHONDONTWRITEBYTECODE="1")
    command = """
from app.main import create_app
from desktop_entry import create_app as desktop_factory
import app.main as main
assert desktop_factory is create_app
assert 'app' not in vars(main)
from unittest.mock import Mock
main.create_app = Mock(return_value=object())
from app.main import app
assert main.app is app
main.create_app.assert_called_once_with()
"""
    subprocess.run([sys.executable, "-B", "-c", command], env=env, check=True)


def test_send_releases_auth_and_account_connection_before_browser_io(settings, monkeypatch):
    app = create_app(settings)
    with TestClient(app) as client:
        account = client.post("/api/accounts", json={"displayName": "browser"}).json()

        async def send(account_id, *, force):
            assert account_id == account["id"]
            assert app.state.engine.pool.checkedout() == 0
            return {"account_id": account_id, "overall": "ok", "results": []}

        monkeypatch.setattr(app.state.browser_manager, "run_send", send)
        response = client.post(f"/api/accounts/{account['id']}/send")
        assert response.status_code == 200, response.text


def test_archive_restore_uses_worker_and_independent_session(settings, monkeypatch):
    app = create_app(settings)
    with TestClient(app) as client:
        loop_thread = client.portal.call(threading.get_ident)

        def restore(session, content, user_id, received_settings):
            assert threading.get_ident() != loop_thread
            assert app.state.engine.pool.checkedout() == 0
            assert received_settings is settings
            assert content == b"invalid archive"
            assert user_id
            raise ValueError("invalid archive")

        monkeypatch.setattr(backup_api, "import_backup_archive", restore)
        response = client.post("/api/backup/import-archive", content=b"invalid archive")
        assert response.status_code == 422
        assert response.json()["detail"] == "invalid archive"


def test_bark_reuses_client_for_send_and_probe_and_closes(monkeypatch):
    clients = []

    def client_factory(**kwargs):
        def respond(request):
            return httpx.Response(200, json={"code": 200})

        client = original(transport=httpx.MockTransport(respond), **kwargs)
        clients.append(client)
        return client

    original = httpx.AsyncClient
    monkeypatch.setattr(httpx, "AsyncClient", client_factory)
    notifier = BarkNotifier(base_url="https://example.test/device")

    async def exercise():
        assert await notifier.send("title", "body")
        ok, _ = await notifier.probe("title", "body")
        assert ok
        assert len(clients) == 1
        assert not clients[0].is_closed
        await notifier.aclose()
        assert clients[0].is_closed

    asyncio.run(exercise())
