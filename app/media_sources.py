from __future__ import annotations

import asyncio
import time
from dataclasses import dataclass
from typing import Any
from urllib.parse import urlsplit

import httpx

from app.alist import AListClient, AListError
from app.database import LibraryDatabase
from app.direct_urls import DirectUrlCache
from app.html_source import HtmlSourceClient
from app.settings import Settings
from app.tvbox import (
    CircuitBreaker,
    TVBoxClient,
    TVBoxError,
    decode_config_payload,
    parse_site,
)


@dataclass
class SourceRuntime:
    config: dict[str, Any]
    client: AListClient | TVBoxClient | HtmlSourceClient
    direct_urls: DirectUrlCache
    active_users: int = 0
    retired: bool = False
    closed: bool = False


def default_media_sources(settings: Settings) -> list[dict[str, Any]]:
    asmr_roots = list(settings.asmr_search_paths) or ["/asmr"]
    asmr_root = asmr_roots[0]
    return [
        {
            "id": "guangya",
            "name": "光鸭",
            "provider": "alist",
            "base_url": settings.alist_base_url,
            "root_path": settings.alist_media_path,
            "section": "feed",
            "scan_mode": "tree",
            "anonymous": False,
            "token": settings.alist_token,
            "username": settings.alist_username,
            "password": settings.alist_password,
            "enabled": True,
        },
        {
            "id": "asmr",
            "name": "asmrgay / asmr",
            "provider": "alist",
            "base_url": settings.asmr_base_url,
            "root_path": asmr_root,
            "root_paths": asmr_roots,
            "section": "asmr",
            "scan_mode": "authors_recursive",
            "anonymous": True,
            "token": "",
            "username": "",
            "password": "",
            "enabled": True,
        },
        {
            "id": "asmr6",
            "name": "asmrgay / asmr6",
            "provider": "alist",
            "base_url": settings.asmr_base_url,
            "root_path": settings.asmr_media_path,
            "section": "asmr",
            "scan_mode": "authors",
            "anonymous": True,
            "token": "",
            "username": "",
            "password": "",
            "enabled": True,
        },
        {
            "id": "91crdjai",
            "name": "91crdjai 短剧",
            "provider": "html",
            "base_url": "https://91crdjai.com",
            "root_path": "/",
            "root_paths": ["/"],
            "section": "drama",
            "scan_mode": "remote_pages",
            "anonymous": True,
            "token": "",
            "username": "",
            "password": "",
            "enabled": True,
        },
    ]


class MediaSourceRegistry:
    def __init__(self, database: LibraryDatabase, settings: Settings):
        self.database = database
        self.settings = settings
        self._runtimes: dict[str, SourceRuntime] = {}
        self._breakers: dict[str, CircuitBreaker] = {}

    async def initialize(self) -> None:
        self.database.seed_media_sources(default_media_sources(self.settings))
        self.database.remove_legacy_cr_drama_sources()
        await self.reload()

    async def reload(self) -> None:
        # Order matters: the wall and the management list render sections in the
        # order the user added them, so the registry must keep the database's
        # ordering instead of collapsing it into a set.
        source_ids = tuple(
            source["id"]
            for source in self.database.list_media_sources(include_disabled=False)
        )
        # Rebuild in database order so the dict's insertion order always mirrors
        # the stored sort_order.
        previous_runtimes = self._runtimes
        runtimes: dict[str, SourceRuntime] = {}
        self._runtimes = runtimes
        for source_id in source_ids:
            runtime = await self._build_runtime(source_id)
            if runtime is not None:
                runtimes[source_id] = runtime
        for runtime in previous_runtimes.values():
            await self._retire_runtime(runtime)
        active_ids = set(runtimes)
        for stale_id in [sid for sid in self._breakers if sid not in active_ids]:
            self._breakers.pop(stale_id, None)

    async def reload_source(self, source_id: str) -> None:
        """Rebuild one source without disturbing where it sits in the order.

        Editing a source (or adding another root folder to it) must never move
        it to the end of the wall: only brand new sources land last.
        """
        runtime = await self._build_runtime(source_id)
        if runtime is None:
            await self._close(source_id)
            return
        # Assigning over an existing key keeps its original position; a new key
        # is appended, which is exactly what a freshly added source should do.
        if source_id in self._runtimes:
            previous = self._runtimes[source_id]
            self._runtimes[source_id] = runtime
            await self._retire_runtime(previous)
        else:
            self._runtimes[source_id] = runtime

    async def _build_runtime(self, source_id: str) -> SourceRuntime | None:
        config = self.database.get_media_source(source_id)
        if not config or not config["enabled"]:
            return None
        extensions = (
            self.settings.asmr_extensions
            if config["section"] == "asmr"
            else self.settings.movie_extensions
            if config["section"] in ("movie", "drama")
            else self.settings.video_extensions
        )
        if config["provider"] == "html":
            client = HtmlSourceClient(self.settings, config["base_url"])
        elif config["provider"] == "tvbox":
            client = TVBoxClient(
                self.settings,
                config_url=config["base_url"],
                config_json=config.get("config_json"),
            )
        else:
            # One client serves every folder this source was given: the scan
            # steps and the direct-URL resolver always name an absolute path, so
            # the "current" folder is only a fallback for callers that predate
            # them.
            roots = list(config.get("root_paths") or [config["root_path"]])
            client = AListClient(
                self.settings,
                base_url=config["base_url"],
                media_path=roots[0] if roots else "/",
                extensions=extensions,
                anonymous=config["anonymous"],
                token=config["token"],
                username=config["username"],
                password=config["password"],
                request_interval_seconds=(
                    self.settings.asmr_request_interval_seconds
                    if config["section"] == "asmr"
                    else 0.0
                ),
                # Only the movie wall tolerates unknown file types (sidecar
                # artwork). A drama library is strictly video, so stray .html or
                # .nfo files must never be indexed as an episode.
                include_unknown_files=config["section"] == "movie",
            )
        self._breakers[source_id] = CircuitBreaker(
            state=str(config.get("circuit_state") or "CLOSED"),
            fail_count=int(config.get("fail_count") or 0),
            cooldown_until=config.get("cooldown_until"),
            latency_ms=config.get("latency_ms"),
        )
        return SourceRuntime(
            config=config,
            client=client,
            direct_urls=DirectUrlCache(
                client.resolve,
                self.settings.direct_url_cache_seconds,
            ),
        )

    def get(self, source_id: str) -> SourceRuntime:
        runtime = self._runtimes.get(source_id)
        if runtime is None:
            raise KeyError(source_id)
        return runtime

    def retain(self, runtime: SourceRuntime) -> None:
        """Keep a runtime alive while a long-running operation uses it."""
        runtime.active_users += 1

    def release(self, runtime: SourceRuntime) -> None:
        """Release a use and close a retired runtime after its last user exits."""
        runtime.active_users = max(0, runtime.active_users - 1)
        if runtime.active_users == 0 and runtime.retired and not runtime.closed:
            asyncio.create_task(self._close_runtime(runtime))

    async def _retire_runtime(self, runtime: SourceRuntime) -> None:
        runtime.retired = True
        if runtime.active_users == 0:
            await self._close_runtime(runtime)

    async def _close_runtime(self, runtime: SourceRuntime) -> None:
        if runtime.closed:
            return
        runtime.closed = True
        await runtime.client.close()

    def ids(self, section: str | None = None) -> tuple[str, ...]:
        return tuple(
            source_id
            for source_id, runtime in self._runtimes.items()
            if section is None or runtime.config["section"] == section
        )

    def name(self, source_id: str) -> str:
        """Return the label the user gave this source, for grouping in the UI."""
        runtime = self._runtimes.get(source_id)
        return str(runtime.config["name"]) if runtime else source_id

    def get_circuit_breaker(self, source_id: str) -> CircuitBreaker:
        breaker = self._breakers.get(source_id)
        if breaker is None:
            config = self.database.get_media_source(source_id) or {}
            breaker = CircuitBreaker(
                state=str(config.get("circuit_state") or "CLOSED"),
                fail_count=int(config.get("fail_count") or 0),
                cooldown_until=config.get("cooldown_until"),
                latency_ms=config.get("latency_ms"),
            )
            self._breakers[source_id] = breaker
        return breaker

    def record_source_success(
        self,
        source_id: str,
        latency_ms: int | None = None,
    ) -> dict[str, Any]:
        breaker = self.get_circuit_breaker(source_id)
        snap = breaker.record_success(latency_ms=latency_ms)
        self.database.update_source_health(
            source_id,
            latency_ms=snap["latency_ms"],
            circuit_state=snap["circuit_state"],
            fail_count=snap["fail_count"],
            cooldown_until=snap["cooldown_until"],
        )
        runtime = self._runtimes.get(source_id)
        if runtime is not None:
            runtime.config.update(snap)
        return snap

    def record_source_failure(
        self,
        source_id: str,
        *,
        force_open: bool = False,
    ) -> dict[str, Any]:
        breaker = self.get_circuit_breaker(source_id)
        snap = breaker.force_open() if force_open else breaker.record_failure()
        self.database.update_source_health(
            source_id,
            circuit_state=snap["circuit_state"],
            fail_count=snap["fail_count"],
            cooldown_until=snap["cooldown_until"],
        )
        runtime = self._runtimes.get(source_id)
        if runtime is not None:
            runtime.config.update(snap)
        return snap

    def top_level_ids(self, provider: str | None = None) -> tuple[str, ...]:
        result: list[str] = []
        for source_id, runtime in self._runtimes.items():
            if runtime.config.get("parent_source_id"):
                continue
            if provider and str(runtime.config.get("provider") or "").lower() != provider.lower():
                continue
            result.append(source_id)
        return tuple(result)

    def alist_hosts(self) -> frozenset[str]:
        hosts: set[str] = set()
        for source in self.database.list_media_sources(include_disabled=True):
            if str(source.get("provider") or "").lower() in {"alist", "openlist"}:
                host = (urlsplit(str(source.get("base_url") or "")).hostname or "").lower()
                if host:
                    hosts.add(host)
        return frozenset(hosts)

    async def ping_source(self, source_id: str, *, timeout: float = 4.0) -> dict[str, Any]:
        runtime = self.get(source_id)
        self.retain(runtime)
        started = time.perf_counter()
        try:
            provider = str(runtime.config.get("provider") or "alist").lower()
            if provider == "tvbox" and isinstance(runtime.client, TVBoxClient):
                probe = await runtime.client.probe(timeout=timeout)
                latency_ms = int(probe["latency_ms"])
            elif provider == "html":
                async with httpx.AsyncClient(follow_redirects=True, timeout=timeout) as http_client:
                    resp = await http_client.get(str(runtime.config["base_url"]))
                    resp.raise_for_status()
                latency_ms = max(1, int((time.perf_counter() - started) * 1000))
            elif isinstance(runtime.client, AListClient):
                roots = list(runtime.config.get("root_paths") or [runtime.config["root_path"]])
                await asyncio.wait_for(runtime.client.list_directory(roots[0] or "/"), timeout=timeout)
                latency_ms = max(1, int((time.perf_counter() - started) * 1000))
            else:
                latency_ms = max(1, int((time.perf_counter() - started) * 1000))
            snap = await asyncio.to_thread(self.record_source_success, source_id, latency_ms)
            return {
                "id": source_id,
                "ok": True,
                "latencyMs": snap["latency_ms"],
                "circuitState": snap["circuit_state"],
                "failCount": snap["fail_count"],
                "error": None,
            }
        except Exception as exc:
            snap = await asyncio.to_thread(self.record_source_failure, source_id)
            return {
                "id": source_id,
                "ok": False,
                "latencyMs": snap["latency_ms"],
                "circuitState": snap["circuit_state"],
                "failCount": snap["fail_count"],
                "error": str(exc),
            }
        finally:
            self.release(runtime)

    async def ping_all_sources(self, *, timeout: float = 4.0) -> list[dict[str, Any]]:
        target_ids = self.top_level_ids()
        if not target_ids:
            return []
        results = await asyncio.gather(
            *(self.ping_source(source_id, timeout=timeout) for source_id in target_ids)
        )
        return list(results)

    async def preflight_source(
        self,
        *,
        provider: str,
        base_url: str,
        root_path: str = "/",
        token: str = "",
        username: str = "",
        password: str = "",
        anonymous: bool = True,
        timeout: float = 4.0,
    ) -> dict[str, Any]:
        """Validate connectivity and protocol before persisting a new/edited source."""
        kind = (provider or "alist").strip().lower()
        started = time.perf_counter()
        raw = (base_url or "").strip().rstrip("/")
        if kind == "tvbox":
            if not raw:
                return {"ok": False, "status_code": 422, "latency_ms": 0, "protocol": "TVBox", "detail": "请填写 TVBox 订阅或 CMS 接口地址"}
            parsed = urlsplit(raw)
            client: TVBoxClient | None = None
            try:
                if parsed.scheme in {"http", "https"} and parsed.netloc:
                    client = TVBoxClient(self.settings, config_url=raw)
                else:
                    config = decode_config_payload(raw)
                    parse_site(config)
                    client = TVBoxClient(self.settings, config_json=config)
                probe = await client.probe(timeout=timeout)
                return probe
            except (TVBoxError, ValueError, httpx.HTTPError) as exc:
                return {
                    "ok": False,
                    "status_code": 502,
                    "latency_ms": max(1, int((time.perf_counter() - started) * 1000)),
                    "protocol": "TVBox",
                    "detail": f"预检失败：{exc}",
                }
            finally:
                if client is not None:
                    await client.close()

        parsed = urlsplit(raw)
        if parsed.scheme not in {"http", "https"} or not parsed.netloc:
            return {"ok": False, "status_code": 422, "latency_ms": 0, "protocol": kind.upper(), "detail": "预检失败：请输入有效的 http(s):// 地址"}

        if kind == "html":
            try:
                async with httpx.AsyncClient(follow_redirects=True, timeout=timeout) as http_client:
                    resp = await http_client.get(raw)
                    resp.raise_for_status()
                latency_ms = max(1, int((time.perf_counter() - started) * 1000))
                return {
                    "ok": True,
                    "status_code": resp.status_code,
                    "latency_ms": latency_ms,
                    "protocol": "HTML",
                    "detail": f"预检通过 · HTTP {resp.status_code} · 延迟 {latency_ms}ms",
                }
            except httpx.HTTPError as exc:
                return {
                    "ok": False,
                    "status_code": 502,
                    "latency_ms": max(1, int((time.perf_counter() - started) * 1000)),
                    "protocol": "HTML",
                    "detail": f"预检失败：{exc}",
                }

        alist_client = AListClient(
            self.settings,
            base_url=raw,
            media_path=root_path or "/",
            anonymous=anonymous and not bool(token or username),
            token=token,
            username=username,
            password=password,
        )
        try:
            items = await asyncio.wait_for(
                alist_client.list_directory(root_path or "/"),
                timeout=timeout,
            )
            latency_ms = max(1, int((time.perf_counter() - started) * 1000))
            proto = "OpenList · 302 直链" if kind == "openlist" else "AList · 302 直链"
            return {
                "ok": True,
                "status_code": 200,
                "latency_ms": latency_ms,
                "protocol": proto,
                "detail": f"预检通过 · HTTP 200 · 延迟 {latency_ms}ms · 目录 {len(items)} 项",
            }
        except (AListError, asyncio.TimeoutError, httpx.HTTPError) as exc:
            return {
                "ok": False,
                "status_code": 502,
                "latency_ms": max(1, int((time.perf_counter() - started) * 1000)),
                "protocol": "AList",
                "detail": f"预检失败：{exc}",
            }
        finally:
            await alist_client.close()

    async def close(self) -> None:
        for source_id in list(self._runtimes):
            await self._close(source_id)

    async def _close(self, source_id: str) -> None:
        runtime = self._runtimes.pop(source_id, None)
        if runtime:
            await self._retire_runtime(runtime)
