from __future__ import annotations

import asyncio
import hashlib
import json
import re
import time
from collections import OrderedDict
from collections.abc import Sequence
from typing import Any
from urllib.parse import quote

from app.database import LibraryDatabase
from app.drama import episode_order_key
from app.media_proxy import is_hls_url
from app.media_sources import MediaSourceRegistry
from app.stream_proxy import StreamProxyService
from app.tvbox import (
    TVBOX_DETAIL_TIMEOUT_SECONDS,
    TVBOX_ISOLATED_TIMEOUT_SECONDS,
    TVBoxClient,
    TVBoxError,
    parse_item,
)

STANDARD_CATEGORIES = ("全部", "剧集", "电影", "动漫", "纪录片", "综艺")

_EXT_PATTERN = re.compile(r"\.[a-z0-9]{2,5}$", re.IGNORECASE)
_BRACKET_NOISE_PATTERN = re.compile(r"[\[\(【（][^\]\)】）]{1,32}[\]\)】）]")
_TECH_NOISE_PATTERN = re.compile(
    r"\b(4k|2160p|1080p|720p|hdr10?|dv|dolby|remux|bluray|blu-ray|web-dl|webrip|h\.?265|x265|hevc|h\.?264|x264|aac|dts|flac|hd|bd)\b",
    re.IGNORECASE,
)
_PUNCT_PATTERN = re.compile(r"[\s·•:：,，.。!！?？'\"`~～\-—_/\\|]+")
_YEAR_PATTERN = re.compile(r"(19|20)\d{2}")

_ITEM_CACHE_TTL_SECONDS = 600.0
_ITEM_CACHE_MAX_ENTRIES = 600


def normalize_media_title(raw_title: str) -> str:
    """Normalize a movie/series title for cross-source deduplication."""
    text = str(raw_title or "").strip()
    if not text:
        return ""
    text = _EXT_PATTERN.sub("", text)
    text = _BRACKET_NOISE_PATTERN.sub(" ", text)
    text = _TECH_NOISE_PATTERN.sub(" ", text)
    text = _PUNCT_PATTERN.sub("", text).lower()
    return text


def make_agg_id(title: str, year: int | None) -> str:
    norm = normalize_media_title(title) or str(title or "unknown").strip().lower()
    digest = hashlib.sha1(f"{norm}|{year or 0}".encode("utf-8")).hexdigest()[:12]
    return f"agg_{digest}"


def classify_category(raw_category: str | None, *, episode_count: int = 1, tags: Sequence[str] = ()) -> str:
    text = f"{raw_category or ''} {' '.join(tags)}".lower()
    if any(k in text for k in ("动漫", "动画", "anime", "番剧", "国漫", "日漫")):
        return "动漫"
    if any(k in text for k in ("纪录", "documentary")):
        return "纪录片"
    if any(k in text for k in ("综艺", "真人秀", "晚会", "variety")):
        return "综艺"
    if any(k in text for k in ("剧", "连续剧", "美剧", "日剧", "韩剧", "港剧", "泰剧", "短剧", "series", "drama")):
        return "剧集"
    if episode_count > 1:
        return "剧集"
    return "电影"


def detect_quality_tag(text: str, source_quality: str = "") -> str:
    hay = f"{text} {source_quality}".lower()
    if "remux" in hay:
        return "4K REMUX"
    if "dolby" in hay or "杜比" in hay:
        return "4K 杜比"
    if "hdr" in hay:
        return "4K HDR"
    if "4k" in hay or "2160p" in hay:
        return "4K 原画"
    if "1080p" in hay or "蓝光" in hay:
        return "1080P"
    if source_quality and source_quality != "自动":
        return source_quality
    return "1080P"


def source_health_level(latency_ms: int | None, circuit_state: str) -> str:
    if circuit_state == "OPEN":
        return "error"
    if circuit_state == "HALF-OPEN" or (latency_ms is not None and latency_ms > 120):
        return "warn"
    if latency_ms is not None and latency_ms <= 60:
        return "excellent"
    return "good"


def source_protocol_label(provider: str, base_url: str = "") -> str:
    kind = (provider or "alist").lower()
    if kind == "openlist":
        return "OpenList · 302 直链"
    if kind == "alist":
        return "AList · 302 直链"
    if kind == "tvbox":
        return "TVBox · CMS API" if "api.php" in base_url.lower() or "provide/vod" in base_url.lower() else "TVBox · 订阅 JSON"
    return "HTML 直连"


def _palette_for_id(item_id: str) -> list[str]:
    palettes = (
        ["#0E1726", "#1E3250", "#3B82F6"],
        ["#1E1612", "#422C1C", "#3B82F6"],
        ["#0D1D1A", "#193832", "#10B981"],
        ["#1A1812", "#3B3420", "#F59E0B"],
        ["#151822", "#263042", "#3B82F6"],
        ["#1A1322", "#2E213D", "#3B82F6"],
    )
    idx = sum(ord(ch) for ch in item_id) % len(palettes)
    return list(palettes[idx])


def _proxied_image_url(raw_url: str | None) -> str:
    url = str(raw_url or "").strip()
    if not url:
        return ""
    if url.startswith("/"):
        return url
    return f"/api/v1/media/image-proxy?url={quote(url, safe='')}"


class MediaAggregator:
    """Dual-track aggregator unifying local AList/SQLite index and live TVBox search."""

    def __init__(
        self,
        database: LibraryDatabase,
        registry: MediaSourceRegistry,
        stream_proxy: StreamProxyService,
    ) -> None:
        self.database = database
        self.registry = registry
        self.stream_proxy = stream_proxy
        self._cache: OrderedDict[str, tuple[float, dict[str, Any]]] = OrderedDict()

    def _put_cache(self, item: dict[str, Any]) -> None:
        item_id = str(item["id"])
        self._cache[item_id] = (time.monotonic() + _ITEM_CACHE_TTL_SECONDS, item)
        self._cache.move_to_end(item_id)
        while len(self._cache) > _ITEM_CACHE_MAX_ENTRIES:
            self._cache.popitem(last=False)

    def _get_cache(self, item_id: str) -> dict[str, Any] | None:
        hit = self._cache.get(item_id)
        if not hit:
            return None
        expires_at, payload = hit
        if expires_at <= time.monotonic():
            self._cache.pop(item_id, None)
            return None
        self._cache.move_to_end(item_id)
        return payload

    def _source_map(self) -> dict[str, dict[str, Any]]:
        sources = self.database.list_media_sources(include_disabled=False)
        mapping: dict[str, dict[str, Any]] = {}
        for src in sources:
            mapping[str(src["id"])] = src
        return mapping

    def _effective_source_meta(
        self,
        source_id: str,
        source_map: dict[str, dict[str, Any]],
    ) -> dict[str, Any]:
        src = source_map.get(source_id) or {}
        parent_id = src.get("parent_source_id")
        health_src_id = str(parent_id or source_id)
        parent = source_map.get(health_src_id) or src
        breaker = self.registry.get_circuit_breaker(health_src_id)
        snap = breaker.snapshot()
        circuit = str(snap["circuit_state"])
        latency = snap["latency_ms"]
        if latency is None:
            latency = parent.get("latency_ms")
        provider = str(parent.get("provider") or src.get("provider") or "alist").lower()
        return {
            "source_id": health_src_id,
            "raw_source_id": source_id,
            "name": str(parent.get("name") or src.get("name") or source_id),
            "provider": "alist" if provider == "openlist" else provider,
            "raw_provider": provider,
            "protocol": source_protocol_label(provider, str(parent.get("base_url") or "")),
            "quality": str(parent.get("quality") or src.get("quality") or "自动"),
            "latency_ms": int(latency) if latency is not None else (25 if provider in {"alist", "openlist"} else 80),
            "circuit_state": circuit,
            "health": source_health_level(latency, circuit),
        }

    def _route_sort_key(self, route: dict[str, Any]) -> tuple[int, int, int]:
        circuit_rank = {"CLOSED": 0, "HALF-OPEN": 1, "OPEN": 2}.get(
            str(route.get("circuit") or "CLOSED"),
            1,
        )
        provider_rank = 0 if route.get("provider") in {"alist", "openlist"} else 1
        latency = int(route.get("latency") if route.get("latency") is not None else 999)
        return (circuit_rank, provider_rank, latency)

    def _row_to_candidate(
        self,
        row: dict[str, Any],
        source_map: dict[str, dict[str, Any]],
    ) -> dict[str, Any] | None:
        title = str(row.get("title") or row.get("name") or "").strip()
        if not title:
            return None
        source_id = str(row.get("source") or "")
        meta = self._effective_source_meta(source_id, source_map)
        year = int(row["year"]) if row.get("year") else None
        if not year:
            ym = _YEAR_PATTERN.search(title)
            if ym:
                year = int(ym.group(0))
        ep_count = max(1, int(row.get("episode_count") or 1))
        raw_tags = row.get("tags")
        tags: list[str] = []
        if isinstance(raw_tags, str) and raw_tags.strip():
            try:
                parsed_tags = json.loads(raw_tags)
                if isinstance(parsed_tags, list):
                    tags = [str(t).strip() for t in parsed_tags if str(t).strip()]
            except ValueError:
                tags = [t.strip() for t in re.split(r"[,，/|]", raw_tags) if t.strip()]
        elif isinstance(raw_tags, list):
            tags = [str(t).strip() for t in raw_tags if str(t).strip()]

        category = classify_category(row.get("category"), episode_count=ep_count, tags=tags)
        quality_tag = detect_quality_tag(
            f"{title} {row.get('name') or ''} {row.get('path') or ''}",
            meta["quality"],
        )
        rating = float(row.get("rating") or 0.0)
        if rating <= 0:
            rating = 8.4 if meta["provider"] == "alist" else 7.6
        poster_raw = str(row.get("poster_url") or row.get("thumb") or "").strip()
        backdrop_raw = str(row.get("backdrop_url") or poster_raw).strip()
        duration_sec = float(row.get("duration_seconds") or 0.0)
        if duration_sec <= 0 and row.get("runtime_minutes"):
            duration_sec = float(row["runtime_minutes"]) * 60.0
        if duration_sec <= 0:
            duration_sec = 2700.0 if ep_count > 1 else 5400.0

        kind = str(row.get("kind") or "video")
        entity_id = str(row.get("entity_id") or row.get("video_id") or "")
        route_id = f"{meta['source_id']}:{kind}:{entity_id}"
        route = {
            "route_id": route_id,
            "source_id": meta["source_id"],
            "raw_source_id": source_id,
            "provider": meta["provider"],
            "raw_provider": meta["raw_provider"],
            "name": f"{meta['name']} ({quality_tag})",
            "short_name": meta["name"],
            "protocol": meta["protocol"],
            "quality": quality_tag,
            "latency": meta["latency_ms"],
            "circuit": meta["circuit_state"],
            "health": meta["health"],
            "kind": kind,
            "entity_id": entity_id,
            "video_id": row.get("video_id"),
            "remote_id": str(row.get("remote_id") or ""),
            "media_format": str(row.get("media_format") or ""),
            "path": str(row.get("path") or ""),
            "episodes_count": ep_count,
            "episodes": list(row.get("episodes") or []),
        }
        return {
            "id": make_agg_id(title, year),
            "title": title,
            "en": str(row.get("original_title") or "").strip().upper(),
            "category": category,
            "year": year or 2024,
            "rating": round(rating, 1),
            "hot": int(rating * 10) + (8 if poster_raw else 0) + (5 if meta["provider"] == "alist" else 0),
            "region": str(row.get("region") or "综合"),
            "quality_tag": quality_tag,
            "episodes_count": ep_count,
            "duration": int(duration_sec),
            "director": str(row.get("director") or ""),
            "cast": str(row.get("cast") or ""),
            "tags": tags[:4] if tags else [category],
            "synopsis": str(row.get("overview") or "暂无剧情简介。"),
            "poster_url": _proxied_image_url(poster_raw),
            "backdrop_url": _proxied_image_url(backdrop_raw),
            "raw_poster_url": poster_raw,
            "palette": _palette_for_id(make_agg_id(title, year)),
            "routes": [route],
        }

    def _merge_candidates(self, candidates: list[dict[str, Any]]) -> list[dict[str, Any]]:
        grouped: dict[str, dict[str, Any]] = {}
        for cand in candidates:
            agg_id = cand["id"]
            existing = grouped.get(agg_id)
            if existing is None:
                grouped[agg_id] = cand
                continue
            # Prefer richer metadata (poster, synopsis, higher rating, more episodes)
            if not existing["poster_url"] and cand["poster_url"]:
                existing["poster_url"] = cand["poster_url"]
                existing["backdrop_url"] = cand["backdrop_url"]
                existing["raw_poster_url"] = cand["raw_poster_url"]
            if existing["synopsis"] == "暂无剧情简介。" and cand["synopsis"] != "暂无剧情简介。":
                existing["synopsis"] = cand["synopsis"]
            if not existing["director"] and cand["director"]:
                existing["director"] = cand["director"]
            if not existing["cast"] and cand["cast"]:
                existing["cast"] = cand["cast"]
            if cand["episodes_count"] > existing["episodes_count"]:
                existing["episodes_count"] = cand["episodes_count"]
            if "4K" in cand["quality_tag"] and "4K" not in existing["quality_tag"]:
                existing["quality_tag"] = cand["quality_tag"]
            if cand["rating"] > existing["rating"]:
                existing["rating"] = cand["rating"]
            existing["hot"] = max(existing["hot"], cand["hot"]) + 4

            seen_routes = {r["route_id"] for r in existing["routes"]}
            for route in cand["routes"]:
                if route["route_id"] not in seen_routes:
                    existing["routes"].append(route)
                    seen_routes.add(route["route_id"])

        items = list(grouped.values())
        for item in items:
            item["routes"].sort(key=self._route_sort_key)
            for idx, route in enumerate(item["routes"]):
                route["is_default"] = idx == 0
            item["source_badges"] = self._build_source_badges(item["routes"])
            self._put_cache(item)
        return items

    @staticmethod
    def _build_source_badges(routes: list[dict[str, Any]]) -> list[dict[str, str]]:
        seen: set[str] = set()
        badges: list[dict[str, str]] = []
        for route in routes:
            provider = "alist" if route["provider"] in {"alist", "openlist"} else "tvbox"
            label = "AList" if provider == "alist" else str(route["short_name"])[:4]
            key = f"{provider}:{label}"
            if key in seen:
                continue
            seen.add(key)
            badges.append({"provider": provider, "label": label})
            if len(badges) >= 2:
                break
        return badges

    def _public_summary(self, item: dict[str, Any]) -> dict[str, Any]:
        return {
            "id": item["id"],
            "title": item["title"],
            "en": item["en"],
            "category": item["category"],
            "year": item["year"],
            "rating": item["rating"],
            "hot": item["hot"],
            "region": item["region"],
            "quality_tag": item["quality_tag"],
            "episodes_count": item["episodes_count"],
            "duration": item["duration"],
            "tags": item["tags"],
            "poster_url": item["poster_url"],
            "backdrop_url": item["backdrop_url"],
            "palette": item["palette"],
            "source_badges": item.get("source_badges") or self._build_source_badges(item["routes"]),
            "routes_count": len(item["routes"]),
        }

    def _non_asmr_enabled_sources(self, source_map: dict[str, dict[str, Any]]) -> list[str]:
        return [
            sid
            for sid, src in source_map.items()
            if src.get("section") != "asmr" and src.get("enabled")
        ]

    async def explore(
        self,
        *,
        category: str = "全部",
        sort: str = "hot",
        quality: str = "全部",
        limit: int = 60,
    ) -> dict[str, Any]:
        source_map = await asyncio.to_thread(self._source_map)
        enabled_ids = self._non_asmr_enabled_sources(source_map)
        rows = await asyncio.to_thread(
            self.database.list_indexed_media_for_aggregation,
            sources=enabled_ids,
            limit=max(120, limit * 3),
        )
        candidates = [
            cand
            for row in rows
            if (cand := self._row_to_candidate(row, source_map)) is not None
        ]
        merged = self._merge_candidates(candidates)

        # Hero carousel items (prefer entries with artwork or top hot score)
        hero_sorted = sorted(
            merged,
            key=lambda x: (1 if x["poster_url"] else 0, x["hot"], x["rating"]),
            reverse=True,
        )
        hero = [self._public_summary(item) for item in hero_sorted[:5]]

        filtered = [
            item
            for item in merged
            if (category == "全部" or item["category"] == category)
            and (quality != "4K" or "4K" in item["quality_tag"])
        ]
        if sort == "rating":
            filtered.sort(key=lambda x: (x["rating"], x["hot"]), reverse=True)
        elif sort == "year":
            filtered.sort(key=lambda x: (x["year"], x["hot"]), reverse=True)
        else:
            filtered.sort(key=lambda x: (x["hot"], x["rating"]), reverse=True)

        return {
            "categories": list(STANDARD_CATEGORIES),
            "hero": hero,
            "items": [self._public_summary(item) for item in filtered[:limit]],
            "total": len(filtered),
        }

    async def search(
        self,
        *,
        query: str,
        source_filter: str = "all",
        timeout: float = TVBOX_ISOLATED_TIMEOUT_SECONDS,
    ) -> dict[str, Any]:
        clean_query = query.strip()
        if not clean_query:
            return {
                "query": "",
                "items": [],
                "sources_queried": 0,
                "sources_completed": 0,
                "sources_failed": 0,
            }

        source_map = await asyncio.to_thread(self._source_map)
        enabled_ids = self._non_asmr_enabled_sources(source_map)

        async def _local_task() -> list[dict[str, Any]]:
            rows = await asyncio.to_thread(
                self.database.list_indexed_media_for_aggregation,
                sources=enabled_ids,
                query=clean_query,
                limit=200,
            )
            return [
                cand
                for row in rows
                if (cand := self._row_to_candidate(row, source_map)) is not None
            ]

        tvbox_top_ids = self.registry.top_level_ids("tvbox") if source_filter != "alist" else ()
        queried = len(tvbox_top_ids) + (1 if enabled_ids else 0)
        completed = 0
        failed = 0

        async def _tvbox_task(source_id: str) -> tuple[bool, list[dict[str, Any]]]:
            breaker = self.registry.get_circuit_breaker(source_id)
            if not breaker.allow_request():
                return False, []
            try:
                runtime = self.registry.get(source_id)
            except KeyError:
                return False, []
            if not isinstance(runtime.client, TVBoxClient):
                return False, []
            self.registry.retain(runtime)
            started = time.perf_counter()
            try:
                rows = await runtime.client.search_isolated(clean_query, timeout=timeout)
                latency_ms = max(1, int((time.perf_counter() - started) * 1000))
                await asyncio.to_thread(self.registry.record_source_success, source_id, latency_ms)
                refreshed_map = await asyncio.to_thread(self._source_map)
                candidates: list[dict[str, Any]] = []
                for row in rows:
                    parsed = parse_item(row)
                    if not parsed.remote_id or not parsed.name:
                        continue
                    episodes_payload = [
                        {"num": i + 1, "name": ep.name, "url": ep.url}
                        for i, ep in enumerate(parsed.episodes)
                    ]
                    ep_count = max(1, len(episodes_payload))
                    synthetic = {
                        "kind": "tvbox_live",
                        "entity_id": parsed.remote_id,
                        "remote_id": parsed.remote_id,
                        "source": source_id,
                        "title": parsed.name,
                        "year": parsed.year,
                        "poster_url": parsed.poster_url,
                        "overview": parsed.overview,
                        "category": row.get("type_name") or parsed.remarks,
                        "tags": parsed.genres,
                        "director": " / ".join(parsed.directors),
                        "cast": " / ".join(parsed.actors),
                        "episode_count": ep_count,
                        "episodes": episodes_payload,
                        "media_format": "m3u8",
                    }
                    cand = self._row_to_candidate(synthetic, refreshed_map)
                    if cand is not None:
                        cand["routes"][0]["remote_id"] = parsed.remote_id
                        candidates.append(cand)
                return True, candidates
            except (TVBoxError, asyncio.TimeoutError, Exception):
                await asyncio.to_thread(self.registry.record_source_failure, source_id)
                return False, []
            finally:
                self.registry.release(runtime)

        local_coro = _local_task()
        tvbox_coros = [_tvbox_task(sid) for sid in tvbox_top_ids]
        local_results, *tvbox_results = await asyncio.gather(local_coro, *tvbox_coros)

        all_candidates: list[dict[str, Any]] = list(local_results)
        if enabled_ids:
            completed += 1
        for ok, cands in tvbox_results:
            if ok:
                completed += 1
                all_candidates.extend(cands)
            else:
                failed += 1

        merged = self._merge_candidates(all_candidates)
        if source_filter == "alist":
            merged = [
                item
                for item in merged
                if any(r["provider"] in {"alist", "openlist"} for r in item["routes"])
            ]
        elif source_filter == "tvbox":
            merged = [
                item
                for item in merged
                if any(r["provider"] == "tvbox" for r in item["routes"])
            ]

        merged.sort(key=lambda x: (x["hot"], x["rating"]), reverse=True)
        return {
            "query": clean_query,
            "items": [self._public_summary(item) for item in merged],
            "sources_queried": queried,
            "sources_completed": completed,
            "sources_failed": failed,
        }

    async def _resolve_item(self, item_id: str) -> dict[str, Any] | None:
        cached = self._get_cache(item_id)
        if cached is not None:
            return cached
        source_map = await asyncio.to_thread(self._source_map)
        enabled_ids = self._non_asmr_enabled_sources(source_map)
        rows = await asyncio.to_thread(
            self.database.list_indexed_media_for_aggregation,
            sources=enabled_ids,
            limit=1000,
        )
        candidates = [
            cand
            for row in rows
            if (cand := self._row_to_candidate(row, source_map)) is not None
        ]
        self._merge_candidates(candidates)
        return self._get_cache(item_id)

    async def _hydrate_route_episodes(
        self,
        item: dict[str, Any],
        route: dict[str, Any],
    ) -> list[dict[str, Any]]:
        if route.get("episodes"):
            return list(route["episodes"])
        kind = route.get("kind")
        if kind == "drama":
            ep_rows = await asyncio.to_thread(self.database.drama_episodes, str(route["entity_id"]))
            ep_rows.sort(key=lambda row: episode_order_key(str(row.get("name") or "")))
            episodes = [
                {
                    "episode_id": f"{route['route_id']}_ep_{i + 1}",
                    "num": i + 1,
                    "name": f"第 {i + 1:02d} 集",
                    "title": str(row.get("name") or f"第 {i + 1:02d} 集"),
                    "duration": int(row.get("duration_seconds") or item.get("duration") or 1800),
                    "video_id": int(row["video_id"]),
                    "media_format": str(row.get("media_format") or ""),
                }
                for i, row in enumerate(ep_rows)
            ]
            route["episodes"] = episodes
            route["episodes_count"] = max(1, len(episodes))
            return episodes

        if route["provider"] == "tvbox":
            remote_id = route.get("remote_id") or str(route.get("path") or "").rstrip("/").rsplit("/", 1)[-1]
            source_id = route["source_id"]
            if remote_id:
                breaker = self.registry.get_circuit_breaker(source_id)
                if breaker.allow_request():
                    try:
                        runtime = self.registry.get(source_id)
                    except KeyError:
                        runtime = None
                    if runtime is not None and isinstance(runtime.client, TVBoxClient):
                        self.registry.retain(runtime)
                        started = time.perf_counter()
                        try:
                            detail = await runtime.client.detail_isolated(
                                remote_id,
                                timeout=TVBOX_DETAIL_TIMEOUT_SECONDS,
                            )
                            latency_ms = max(1, int((time.perf_counter() - started) * 1000))
                            await asyncio.to_thread(self.registry.record_source_success, source_id, latency_ms)
                            if detail.overview and item.get("synopsis") == "暂无剧情简介。":
                                item["synopsis"] = detail.overview
                            if detail.directors and not item.get("director"):
                                item["director"] = " / ".join(detail.directors)
                            if detail.actors and not item.get("cast"):
                                item["cast"] = " / ".join(detail.actors)
                            episodes = [
                                {
                                    "episode_id": f"{route['route_id']}_ep_{i + 1}",
                                    "num": i + 1,
                                    "name": ep.name or f"第 {i + 1:02d} 集",
                                    "title": ep.name or f"第 {i + 1:02d} 集",
                                    "duration": int(item.get("duration") or 2700),
                                    "url": ep.url,
                                    "video_id": route.get("video_id"),
                                }
                                for i, ep in enumerate(detail.episodes)
                            ]
                            route["episodes"] = episodes
                            route["episodes_count"] = max(1, len(episodes))
                            return episodes
                        except (TVBoxError, asyncio.TimeoutError, Exception):
                            await asyncio.to_thread(self.registry.record_source_failure, source_id)
                        finally:
                            self.registry.release(runtime)

        # Single movie / standalone video
        episodes = [
            {
                "episode_id": f"{route['route_id']}_ep_01",
                "num": 1,
                "name": "正片",
                "title": item["title"],
                "duration": int(item.get("duration") or 5400),
                "video_id": route.get("video_id"),
                "media_format": route.get("media_format") or "",
            }
        ]
        route["episodes"] = episodes
        return episodes

    async def detail(self, item_id: str) -> dict[str, Any] | None:
        item = await self._resolve_item(item_id)
        if item is None:
            return None
        source_map = await asyncio.to_thread(self._source_map)
        # Refresh route health and hydrate episodes concurrently
        for route in item["routes"]:
            meta = self._effective_source_meta(route["raw_source_id"], source_map)
            route["latency"] = meta["latency_ms"]
            route["circuit"] = meta["circuit_state"]
            route["health"] = meta["health"]
        item["routes"].sort(key=self._route_sort_key)

        await asyncio.gather(
            *(self._hydrate_route_episodes(item, route) for route in item["routes"])
        )
        max_eps = max((len(r.get("episodes") or []) for r in item["routes"]), default=1)
        item["episodes_count"] = max(item["episodes_count"], max_eps)
        self._put_cache(item)

        public_routes = []
        for idx, r in enumerate(item["routes"]):
            public_routes.append(
                {
                    "route_id": r["route_id"],
                    "source_id": r["source_id"],
                    "provider": r["provider"],
                    "name": r["name"],
                    "short_name": r["short_name"],
                    "protocol": r["protocol"],
                    "quality": r["quality"],
                    "latency": r["latency"],
                    "circuit": r["circuit"],
                    "health": r["health"],
                    "is_default": idx == 0,
                    "episodes": [
                        {
                            "episode_id": ep.get("episode_id") or f"{r['route_id']}_ep_{i + 1}",
                            "num": int(ep.get("num") or (i + 1)),
                            "name": str(ep.get("name") or f"第 {i + 1:02d} 集"),
                            "title": str(ep.get("title") or ep.get("name") or f"第 {i + 1:02d} 集"),
                            "duration": int(ep.get("duration") or item["duration"]),
                        }
                        for i, ep in enumerate(r.get("episodes") or [])
                    ],
                }
            )
        return {
            **self._public_summary(item),
            "director": item["director"],
            "cast": item["cast"],
            "synopsis": item["synopsis"],
            "routes": public_routes,
        }

    async def play_info(
        self,
        *,
        item_id: str,
        route_id: str | None = None,
        episode: int = 1,
    ) -> dict[str, Any]:
        item = await self._resolve_item(item_id)
        if item is None:
            raise KeyError("未找到目标影视条目")
        routes = list(item["routes"])
        if not routes:
            raise TVBoxError("当前条目没有可用播放线路")

        selected = next((r for r in routes if r["route_id"] == route_id), None)
        if selected is None or (selected["circuit"] == "OPEN" and len(routes) > 1):
            selected = next((r for r in routes if r["circuit"] != "OPEN"), routes[0])

        episodes = await self._hydrate_route_episodes(item, selected)
        ep_index = max(0, min(int(episode) - 1, max(0, len(episodes) - 1)))
        ep_obj = episodes[ep_index] if episodes else {}

        fallback_chain = [
            {"route_id": r["route_id"], "name": r["short_name"], "provider": r["provider"]}
            for r in routes
            if r["route_id"] != selected["route_id"]
        ]

        # Enforce strict AList 302 direct playback rule: NEVER proxy AList byte streams!
        if selected["provider"] in {"alist", "openlist"}:
            video_id = ep_obj.get("video_id") or selected.get("video_id")
            if not video_id:
                raise TVBoxError("AList 视频记录缺失")
            raw_fmt = str(ep_obj.get("media_format") or selected.get("media_format") or "").lower()
            fmt = "hls" if raw_fmt == "m3u8" else (raw_fmt or "mp4")
            return {
                "item_id": item["id"],
                "route_id": selected["route_id"],
                "source_id": selected["source_id"],
                "episode": ep_index + 1,
                "play_mode": "direct",
                "media_url": f"/api/videos/{int(video_id)}/play",
                "format": fmt,
                "playback_headers": {},
                "subtitles": [],
                "audio_tracks": ["默认音轨"],
                "fallback_chain": fallback_chain,
            }

        if selected["provider"] == "html":
            video_id = ep_obj.get("video_id") or selected.get("video_id")
            return {
                "item_id": item["id"],
                "route_id": selected["route_id"],
                "source_id": selected["source_id"],
                "episode": ep_index + 1,
                "play_mode": "direct",
                "media_url": f"/api/videos/{int(video_id)}/play?episode={ep_index}",
                "format": "hls",
                "playback_headers": {},
                "subtitles": [],
                "audio_tracks": ["默认音轨"],
                "fallback_chain": fallback_chain,
            }

        # TVBox route: resolve upstream play URL and serve via stream_proxy (206 Range + M3U8 rewrite)
        raw_url = str(ep_obj.get("url") or "").strip()
        if not raw_url:
            remote_id = selected.get("remote_id") or str(selected.get("path") or "").rstrip("/").rsplit("/", 1)[-1]
            runtime = self.registry.get(selected["source_id"])
            if not isinstance(runtime.client, TVBoxClient):
                raise TVBoxError("TVBox 运行时不可用")
            raw_url, _ = await runtime.client.resolve(remote_id, ep_index)

        playlist = is_hls_url(raw_url, selected.get("media_format"))
        proxied_url = self.stream_proxy.register_tvbox_stream(
            raw_url,
            playlist_hint=playlist,
            blocked_hosts=self.registry.alist_hosts(),
        )
        return {
            "item_id": item["id"],
            "route_id": selected["route_id"],
            "source_id": selected["source_id"],
            "episode": ep_index + 1,
            "play_mode": "proxy",
            "media_url": proxied_url,
            "format": "hls" if playlist else "mp4",
            "playback_headers": {},
            "subtitles": [],
            "audio_tracks": ["默认音轨"],
            "fallback_chain": fallback_chain,
        }
