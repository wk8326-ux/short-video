from __future__ import annotations

import asyncio
import importlib
import sqlite3
import sys

import httpx
import pytest
from fastapi import FastAPI, Request
from fastapi.testclient import TestClient

from app.database import LibraryDatabase
from app.media_proxy import MediaProxyError
from app.stream_proxy import StreamProxyService, validate_proxy_target
from app.tvbox import (
    CIRCUIT_COOLDOWN_SECONDS,
    CircuitBreaker,
    TVBoxClient,
    TVBoxError,
)


def _boot_main(monkeypatch, tmp_path):
    monkeypatch.setenv("ALIST_BASE_URL", "https://alist.example.com")
    monkeypatch.setenv("ALIST_MEDIA_PATH", "/media")
    monkeypatch.setenv("ALIST_TOKEN", "super-secret-alist-token")
    monkeypatch.setenv("ASMR_BASE_URL", "https://asmr.example.com")
    monkeypatch.setenv("ASMR_MEDIA_PATH", "/asmr6")
    monkeypatch.setenv("DATABASE_PATH", str(tmp_path / "library.db"))
    monkeypatch.setenv("STATIC_DIR", str(tmp_path / "static"))
    monkeypatch.setenv("AUTH_PASSWORD_HASH", "scrypt:test")
    monkeypatch.setenv("SESSION_SECRET", "test-session-secret-with-at-least-32-characters")

    sys.modules.pop("app.main", None)
    main = importlib.import_module("app.main")

    def discard_background(coroutine, *, name: str) -> None:
        del name
        coroutine.close()

    monkeypatch.setattr(main, "spawn_background", discard_background)
    return main


def test_database_migration_and_v1_favorites_history(tmp_path):
    db_path = tmp_path / "legacy.db"
    # Simulate an older database without health columns on media_sources
    with sqlite3.connect(db_path) as conn:
        conn.execute(
            """
            CREATE TABLE media_sources (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                provider TEXT NOT NULL DEFAULT 'alist',
                base_url TEXT NOT NULL,
                root_path TEXT NOT NULL,
                root_paths TEXT NOT NULL DEFAULT '["/media"]',
                excluded_paths TEXT NOT NULL DEFAULT '[]',
                section TEXT NOT NULL,
                scan_mode TEXT NOT NULL DEFAULT 'tree',
                anonymous INTEGER NOT NULL DEFAULT 1,
                token TEXT NOT NULL DEFAULT '',
                username TEXT NOT NULL DEFAULT '',
                password TEXT NOT NULL DEFAULT '',
                enabled INTEGER NOT NULL DEFAULT 1,
                last_scan_success INTEGER,
                last_scan_error TEXT,
                directories INTEGER NOT NULL DEFAULT 0,
                sort_order INTEGER NOT NULL DEFAULT 0,
                created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
                updated_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP
            )
            """
        )
        conn.execute(
            "INSERT INTO media_sources(id, name, base_url, root_path, section) VALUES('old1', '老源', 'https://a.example', '/media', 'movie')"
        )
        conn.commit()

    db = LibraryDatabase(str(db_path))
    db.initialize()

    migrated = db.get_media_source("old1")
    assert migrated is not None
    assert migrated["circuit_state"] == "CLOSED"
    assert migrated["fail_count"] == 0
    assert migrated["latency_ms"] is None
    assert migrated["quality"] == "自动"

    db.update_source_health(
        "old1",
        latency_ms=28,
        circuit_state="OPEN",
        fail_count=3,
        cooldown_until=123456.0,
    )
    updated = db.get_media_source("old1")
    assert updated is not None
    assert updated["latency_ms"] == 28
    assert updated["circuit_state"] == "OPEN"
    assert updated["fail_count"] == 3
    assert updated["cooldown_until"] == 123456.0

    # Favorites CRUD
    fav = db.upsert_v1_favorite(
        {
            "item_id": "agg_001",
            "title": "沙丘 2",
            "category": "电影",
            "year": 2024,
            "rating": 8.5,
            "quality_tag": "4K 原画",
        }
    )
    assert fav["item_id"] == "agg_001"
    assert len(db.list_v1_favorites()) == 1
    assert "agg_001" in db.v1_favorite_ids()
    assert db.delete_v1_favorite("agg_001") is True
    assert db.list_v1_favorites() == []

    # Watch history CRUD
    hist = db.upsert_v1_history(
        {
            "item_id": "agg_002",
            "title": "三体",
            "category": "剧集",
            "episode": 7,
            "episodes_count": 30,
            "position_sec": 1458.5,
            "duration_sec": 2760.0,
            "route_id": "guangya:drama:d1",
        }
    )
    assert hist["episode"] == 7
    assert hist["position_sec"] == 1458.5
    items = db.list_v1_history()
    assert len(items) == 1
    assert items[0]["route_id"] == "guangya:drama:d1"
    assert db.delete_v1_history("agg_002") is True
    assert db.clear_v1_history() == 0


def test_circuit_breaker_state_machine_and_timeout_isolation():
    cb = CircuitBreaker(failure_threshold=3, cooldown_seconds=CIRCUIT_COOLDOWN_SECONDS)
    now = 1000.0

    assert cb.allow_request(now) is True
    assert cb.record_failure(now)["circuit_state"] == "CLOSED"
    assert cb.record_failure(now + 1)["circuit_state"] == "CLOSED"
    snap = cb.record_failure(now + 2)
    assert snap["circuit_state"] == "OPEN"
    assert snap["fail_count"] == 3
    assert snap["cooldown_until"] == pytest.approx(now + 2 + CIRCUIT_COOLDOWN_SECONDS)

    # Blocked while cooling down
    assert cb.allow_request(now + 100) is False
    assert cb.effective_state(now + 100) == "OPEN"

    # Transitions to HALF-OPEN after 300s cooldown
    after_cooldown = now + 2 + CIRCUIT_COOLDOWN_SECONDS
    assert cb.effective_state(after_cooldown) == "HALF-OPEN"
    assert cb.allow_request(after_cooldown) is True
    # Only one probe allowed while half-open
    assert cb.allow_request(after_cooldown) is False

    # Probe failure goes back to OPEN
    snap2 = cb.record_failure(after_cooldown + 1)
    assert snap2["circuit_state"] == "OPEN"

    # Second cooldown -> probe success restores CLOSED
    t3 = after_cooldown + 1 + CIRCUIT_COOLDOWN_SECONDS
    assert cb.allow_request(t3) is True
    snap3 = cb.record_success(latency_ms=42, now=t3 + 0.2)
    assert snap3["circuit_state"] == "CLOSED"
    assert snap3["fail_count"] == 0
    assert snap3["latency_ms"] == 42

    # Timeout isolation on TVBoxClient
    async def slow_handler(_request):
        await asyncio.sleep(0.4)
        return httpx.Response(200, json={"list": []})

    async def run_timeout():
        client = TVBoxClient(
            None,
            httpx.AsyncClient(transport=httpx.MockTransport(slow_handler)),
            config_url="https://tv.example.com/api.php/provide/vod/",
        )
        try:
            with pytest.raises(TVBoxError):
                await client.search_isolated("沙丘", timeout=0.05)
        finally:
            await client.close()

    asyncio.run(run_timeout())


from starlette.requests import Request as StarletteRequest
from starlette.responses import StreamingResponse


def _make_proxy_request(
    method: str = "GET",
    headers: tuple[tuple[str, str], ...] = (),
) -> StarletteRequest:
    async def receive():
        return {"type": "http.request", "body": b"", "more_body": False}

    return StarletteRequest(
        {
            "type": "http",
            "asgi": {"version": "3.0"},
            "http_version": "1.1",
            "method": method,
            "scheme": "http",
            "path": "/api/v1/stream/proxy",
            "raw_path": b"/api/v1/stream/proxy",
            "query_string": b"",
            "root_path": "",
            "headers": [(k.lower().encode(), v.encode()) for k, v in headers],
            "server": ("testserver", 80),
            "client": ("testclient", 12345),
        },
        receive,
    )


@pytest.mark.asyncio
async def test_stream_proxy_206_range_m3u8_rewrite_and_alist_guard():
    # Must refuse AList host and private hosts
    with pytest.raises(MediaProxyError):
        validate_proxy_target(
            "https://alist.example.com/d/movie.mp4",
            blocked_hosts=frozenset({"alist.example.com"}),
        )
    with pytest.raises(MediaProxyError):
        validate_proxy_target("http://127.0.0.1:8080/live.m3u8")

    def upstream_handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/vod/index.m3u8":
            playlist = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\nseg_01.ts\n"
            return httpx.Response(
                200,
                stream=httpx.ByteStream(playlist.encode("utf-8")),
                headers={"Content-Type": "application/vnd.apple.mpegurl"},
            )
        if request.url.path == "/vod/movie.mp4":
            range_header = request.headers.get("range", "")
            if range_header == "bytes=0-3":
                return httpx.Response(
                    206,
                    stream=httpx.ByteStream(b"ABCD"),
                    headers={
                        "Content-Type": "video/mp4",
                        "Content-Range": "bytes 0-3/10",
                        "Accept-Ranges": "bytes",
                    },
                )
            return httpx.Response(
                200,
                stream=httpx.ByteStream(b"ABCDEFGHIJ"),
                headers={"Content-Type": "video/mp4"},
            )
        return httpx.Response(404)

    proxy = StreamProxyService(
        allow_private_hosts=False,
        client=httpx.AsyncClient(transport=httpx.MockTransport(upstream_handler)),
    )
    m3u8_url = proxy.register_tvbox_stream(
        "https://cdn.tvbox.example/vod/index.m3u8",
        blocked_hosts=frozenset({"alist.example.com"}),
    )
    assert m3u8_url.startswith("/api/v1/stream/proxy?token=")
    m3u8_token = m3u8_url.split("token=", 1)[1]

    mp4_url = proxy.register_tvbox_stream(
        "https://cdn.tvbox.example/vod/movie.mp4",
        blocked_hosts=frozenset({"alist.example.com"}),
    )
    mp4_token = mp4_url.split("token=", 1)[1]

    r1 = await proxy.handle_stream(m3u8_token, _make_proxy_request())
    assert r1.status_code == 200
    text1 = r1.body.decode("utf-8")
    assert "/api/v1/stream/proxy?token=" in text1
    assert "seg_01.ts" not in text1
    assert 'URI="/api/v1/stream/proxy?token=' in text1

    r2 = await proxy.handle_stream(
        mp4_token,
        _make_proxy_request(headers=(("Range", "bytes=0-3"),)),
    )
    assert r2.status_code == 206
    assert r2.headers["content-range"] == "bytes 0-3/10"
    if isinstance(r2, StreamingResponse):
        body2 = b"".join([chunk async for chunk in r2.body_iterator])
    else:
        body2 = r2.body
    assert body2 == b"ABCD"
    await proxy.close()


def test_v1_dual_track_endpoints_auth_sanitization_and_direct_alist(monkeypatch, tmp_path):
    main = _boot_main(monkeypatch, tmp_path)
    cookie = f"short_session={main.session_manager.issue()}"
    headers = {"Cookie": cookie}

    with TestClient(main.app) as client:
        # 1. Auth guard on /api/v1/*
        assert client.get("/api/v1/media/explore").status_code == 401
        assert client.get("/api/v1/sources").status_code == 401

        # 2. Seed an AList movie row in SQLite
        main.database.replace_scan(
            [
                {
                    "path": "/media/沙丘2 (2024).mkv",
                    "name": "沙丘2 (2024).mkv",
                    "size": 4096,
                    "modified": "2026-08-17",
                    "thumb": "https://img.example.com/dune2.jpg",
                    "duration_seconds": 9960,
                    "media_format": "mkv",
                }
            ],
            source="guangya",
        )
        main.database.sync_movie_index("guangya", main.parse_movie_filename)

        # 3. Add a TVBox source and mock its live search & detail
        tvbox_src = main.database.add_media_source(
            {
                "id": "tv_lz",
                "name": "量子云",
                "provider": "tvbox",
                "base_url": "https://tv.lz.example/api.php/provide/vod/",
                "root_path": "/",
                "section": "movie",
                "scan_mode": "tvbox",
                "quality": "1080P",
                "enabled": True,
            }
        )
        assert tvbox_src["id"] == "tv_lz"
        asyncio.run(main.source_registry.reload())

        async def mock_tv_search(query: str, *, timeout: float = 4.0):
            del query, timeout
            return [
                {
                    "vod_id": "9001",
                    "vod_name": "沙丘2",
                    "vod_year": "2024",
                    "vod_pic": "https://tv.img.example/dune2.jpg",
                    "vod_remarks": "HD",
                    "vod_content": "沙漠史诗",
                    "vod_play_from": "lzm3u8",
                    "vod_play_url": "正片$https://stream.lz.example/dune2/index.m3u8",
                }
            ]

        monkeypatch.setattr(
            main.source_registry.get("tv_lz").client,
            "search_isolated",
            mock_tv_search,
        )

        # 4. Token sanitization on sources list
        src_resp = client.get("/api/v1/sources", headers=headers)
        assert src_resp.status_code == 200
        src_items = src_resp.json()["items"]
        assert any(s["id"] == "guangya" for s in src_items)
        guangya_item = next(s for s in src_items if s["id"] == "guangya")
        assert guangya_item["tokenConfigured"] is True
        assert "token" not in guangya_item
        assert "password" not in guangya_item
        assert "super-secret-alist-token" not in src_resp.text

        # 5. Explore & concurrent search deduplication
        exp_resp = client.get("/api/v1/media/explore", headers=headers)
        assert exp_resp.status_code == 200
        assert len(exp_resp.json()["items"]) >= 1

        search_resp = client.get("/api/v1/media/search?q=沙丘2", headers=headers)
        assert search_resp.status_code == 200
        search_items = search_resp.json()["items"]
        # Both AList and TVBox matched "沙丘2 (2024)" and deduplicated into 1 item with 2 routes!
        assert len(search_items) == 1
        agg_id = search_items[0]["id"]
        assert search_items[0]["routes_count"] == 2

        detail_resp = client.get(f"/api/v1/media/detail?id={agg_id}", headers=headers)
        assert detail_resp.status_code == 200
        routes = detail_resp.json()["routes"]
        assert routes[0]["provider"] == "alist"
        assert routes[1]["provider"] == "tvbox"

        # 6. AList MUST use play_mode: "direct" (302 direct URL); TVBox uses stream proxy
        alist_play = client.get(
            f"/api/v1/media/play-info?item_id={agg_id}&route_id={routes[0]['route_id']}&episode=1",
            headers=headers,
        )
        assert alist_play.status_code == 200
        alist_data = alist_play.json()
        assert alist_data["play_mode"] == "direct"
        assert alist_data["media_url"].startswith("/api/videos/")

        tv_play = client.get(
            f"/api/v1/media/play-info?item_id={agg_id}&route_id={routes[1]['route_id']}&episode=1",
            headers=headers,
        )
        assert tv_play.status_code == 200
        tv_data = tv_play.json()
        assert tv_data["play_mode"] == "proxy"
        assert tv_data["media_url"].startswith("/api/v1/stream/proxy?token=")

        # 7. Report failure triggers circuit breaker OPEN
        fail_resp = client.post("/api/v1/sources/tv_lz/report-failure", headers=headers)
        assert fail_resp.status_code == 200
        assert fail_resp.json()["circuit_state"] == "OPEN"

        # 8. Favorites & History V1 routes
        assert client.put(f"/api/v1/favorites/{agg_id}", json={"title": "沙丘2"}, headers=headers).status_code == 200
        assert len(client.get("/api/v1/favorites", headers=headers).json()["items"]) == 1
        assert client.delete(f"/api/v1/favorites/{agg_id}", headers=headers).status_code == 200

        assert (
            client.put(
                f"/api/v1/history/{agg_id}",
                json={"title": "沙丘2", "episode": 1, "position_sec": 320, "duration_sec": 9960},
                headers=headers,
            ).status_code
            == 200
        )
        assert len(client.get("/api/v1/history", headers=headers).json()["items"]) == 1

        # 9. Legacy endpoints still alive for Android APK
        assert client.get("/api/health", headers=headers).status_code == 200
        assert client.get("/api/feed", headers=headers).status_code == 200
        assert client.get("/api/asmr/authors", headers=headers).status_code == 200
