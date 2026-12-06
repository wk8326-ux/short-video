from __future__ import annotations

import asyncio
import base64
import binascii
import json
import re
import time
from collections.abc import Sequence
from dataclasses import dataclass
from typing import Any
from urllib.parse import quote, urljoin, urlsplit, urlunsplit

import httpx


class TVBoxError(RuntimeError):
    pass


CIRCUIT_FAILURE_THRESHOLD = 3
CIRCUIT_COOLDOWN_SECONDS = 300.0
TVBOX_ISOLATED_TIMEOUT_SECONDS = 4.0
TVBOX_DETAIL_TIMEOUT_SECONDS = 5.0

TVBOX_HTTP_RETRIES = 3
TVBOX_TRANSIENT_STATUS = frozenset(
    {408, 425, 429, 500, 502, 503, 504, 520, 521, 522, 524, 529}
)


class CircuitBreaker:
    """3-state circuit breaker: CLOSED -> OPEN (300s cooldown) -> HALF-OPEN."""

    def __init__(
        self,
        *,
        failure_threshold: int = CIRCUIT_FAILURE_THRESHOLD,
        cooldown_seconds: float = CIRCUIT_COOLDOWN_SECONDS,
        state: str = "CLOSED",
        fail_count: int = 0,
        cooldown_until: float | None = None,
        latency_ms: int | None = None,
    ) -> None:
        self.failure_threshold = max(1, int(failure_threshold))
        self.cooldown_seconds = max(1.0, float(cooldown_seconds))
        self.state = state if state in {"CLOSED", "OPEN", "HALF-OPEN"} else "CLOSED"
        self.fail_count = max(0, int(fail_count))
        self.cooldown_until = float(cooldown_until) if cooldown_until is not None else None
        self.latency_ms = int(latency_ms) if latency_ms is not None else None
        self._half_open_in_flight = False

    def effective_state(self, now: float | None = None) -> str:
        ts = time.time() if now is None else float(now)
        if self.state == "OPEN" and self.cooldown_until is not None and ts >= self.cooldown_until:
            return "HALF-OPEN"
        return self.state

    def allow_request(self, now: float | None = None) -> bool:
        ts = time.time() if now is None else float(now)
        current = self.effective_state(ts)
        if current == "CLOSED":
            return True
        if current == "HALF-OPEN":
            if self.state == "OPEN":
                self.state = "HALF-OPEN"
                self._half_open_in_flight = False
            if self._half_open_in_flight:
                return False
            self._half_open_in_flight = True
            return True
        return False

    def record_success(
        self,
        latency_ms: int | None = None,
        now: float | None = None,
    ) -> dict[str, Any]:
        del now
        self.state = "CLOSED"
        self.fail_count = 0
        self.cooldown_until = None
        self._half_open_in_flight = False
        if latency_ms is not None:
            self.latency_ms = max(0, int(latency_ms))
        return self.snapshot()

    def record_failure(self, now: float | None = None) -> dict[str, Any]:
        ts = time.time() if now is None else float(now)
        current = self.effective_state(ts)
        self._half_open_in_flight = False
        if current == "HALF-OPEN":
            self.state = "OPEN"
            self.fail_count = max(self.fail_count + 1, self.failure_threshold)
            self.cooldown_until = ts + self.cooldown_seconds
            return self.snapshot(ts)
        self.fail_count += 1
        if self.fail_count >= self.failure_threshold:
            self.state = "OPEN"
            self.cooldown_until = ts + self.cooldown_seconds
        else:
            self.state = "CLOSED"
        return self.snapshot(ts)

    def force_open(self, now: float | None = None) -> dict[str, Any]:
        ts = time.time() if now is None else float(now)
        self.state = "OPEN"
        self.fail_count = max(self.fail_count, self.failure_threshold)
        self.cooldown_until = ts + self.cooldown_seconds
        self._half_open_in_flight = False
        return self.snapshot(ts)

    def snapshot(self, now: float | None = None) -> dict[str, Any]:
        return {
            "circuit_state": self.effective_state(now),
            "fail_count": self.fail_count,
            "cooldown_until": self.cooldown_until,
            "latency_ms": self.latency_ms,
        }


@dataclass(frozen=True)
class TVBoxCategory:
    remote_id: str
    name: str


@dataclass(frozen=True)
class TVBoxEpisode:
    name: str
    url: str


@dataclass(frozen=True)
class TVBoxItem:
    remote_id: str
    name: str
    poster_url: str
    year: int | None
    remarks: str
    overview: str
    actors: list[str]
    directors: list[str]
    genres: list[str]
    play_from: list[str]
    episodes: list[TVBoxEpisode]
    episode_groups: tuple[tuple[str, tuple[TVBoxEpisode, ...]], ...] = ()


def decode_config_payload(payload: str | bytes) -> dict[str, Any]:
    """Read a TVBox config in JSON, Base64 or hex form.

    Some providers wrap the JSON in Base64 or hex to keep plain-text hosts from
    casually hot-linking it. Only encoding is unwrapped here; encrypted and
    spider-based configurations are deliberately out of scope because the
    server must never execute remote JavaScript or JAR code.
    """
    if isinstance(payload, bytes):
        text = payload.decode("utf-8-sig", errors="replace")
    else:
        text = payload.strip()
    for decoder in (_decode_plain, _decode_base64, _decode_hex):
        result = decoder(text)
        if result is not None:
            return result
    raise TVBoxError("TVBox 配置格式不支持，请提供 JSON、Base64 或 HEX 编码的配置")


def _decode_plain(text: str) -> dict[str, Any] | None:
    try:
        value = json.loads(text)
    except ValueError:
        return None
    return value if isinstance(value, dict) else None


def _decode_base64(text: str) -> dict[str, Any] | None:
    compact = re.sub(r"\s+", "", text)
    if not compact or not re.fullmatch(r"[A-Za-z0-9+/_=-]+", compact):
        return None
    try:
        raw = base64.urlsafe_b64decode(compact + "=" * (-len(compact) % 4))
        value = json.loads(raw.decode("utf-8-sig", errors="replace"))
    except (ValueError, UnicodeDecodeError, binascii.Error):
        return None
    return value if isinstance(value, dict) else None


def _decode_hex(text: str) -> dict[str, Any] | None:
    compact = re.sub(r"\s+", "", text)
    if not compact or not re.fullmatch(r"[0-9a-fA-F]+", compact) or len(compact) % 2:
        return None
    try:
        value = json.loads(bytes.fromhex(compact).decode("utf-8-sig", errors="replace"))
    except (ValueError, UnicodeDecodeError):
        return None
    return value if isinstance(value, dict) else None


def parse_categories(config: dict[str, Any]) -> list[TVBoxCategory]:
    categories: list[TVBoxCategory] = []
    seen: set[str] = set()

    def add(value: Any) -> None:
        if isinstance(value, dict):
            remote_id = str(value.get("type_id") or value.get("class_id") or "").strip()
            name = str(value.get("type_name") or value.get("class_name") or "").strip()
        else:
            remote_id = str(value or "").strip()
            name = remote_id
        if not remote_id or not name or remote_id in seen:
            return
        seen.add(remote_id)
        categories.append(TVBoxCategory(remote_id=remote_id, name=name))

    for block in ("class", "classes"):
        value = config.get(block)
        if isinstance(value, list):
            for item in value:
                add(item)
    sites = config.get("sites")
    if isinstance(sites, list) and not categories:
        for site in sites:
            if isinstance(site, dict):
                add(site.get("type"))
    return categories


def parse_site(config: dict[str, Any]) -> tuple[str, str]:
    sites = config.get("sites")
    if not isinstance(sites, list):
        raise TVBoxError("TVBox 配置缺少 sites")
    preferred = [site for site in sites if isinstance(site, dict) and str(site.get("api") or "").lower().startswith("http")]
    site = preferred[0] if preferred else next((site for site in sites if isinstance(site, dict)), None)
    if not site:
        raise TVBoxError("TVBox 配置缺少可用的站点")
    api = str(site.get("api") or "").strip()
    spider = str(site.get("spider") or "").strip()
    return api, spider


def normalize_cms_url(
    base_url: str,
    *,
    category: str | None = None,
    page: int = 1,
    action: str = "list",
) -> str:
    parsed = urlsplit(base_url)
    if parsed.scheme not in {"http", "https"} or not parsed.netloc:
        raise TVBoxError("TVBox 站点地址必须是有效的 HTTP(S) 地址")
    query: list[tuple[str, str]] = []
    for key, value in [
        item.split("=", 1) for item in parsed.query.split("&") if "=" in item
    ]:
        if key != "ac":
            query.append((key, value))
    query.insert(0, ("ac", action))
    if action == "list":
        if category:
            query.extend([("t", category), ("pg", str(page))])
        else:
            query.append(("pg", str(page)))
    return urlunsplit((parsed.scheme, parsed.netloc, parsed.path, "&".join(f"{key}={quote(value)}" for key, value in query), parsed.fragment))


def is_cms_api_url(value: str) -> bool:
    """Accept standalone MacCMS-style APIs as single-site TVBox sources."""
    parsed = urlsplit(value)
    return (
        parsed.scheme in {"http", "https"}
        and bool(parsed.netloc)
        and ("api.php" in parsed.path.lower() or "provide/vod" in parsed.path.lower())
    )


def parse_total(payload: dict[str, Any]) -> int:
    for key in ("total", "total_count", "count"):
        try:
            value = int(payload.get(key) or 0)
        except (TypeError, ValueError):
            value = 0
        if value > 0:
            return value
    return 0


def parse_page_count(payload: dict[str, Any]) -> int:
    for key in ("pagecount", "page_count", "total_page"):
        try:
            value = int(payload.get(key) or 0)
        except (TypeError, ValueError):
            value = 0
        if value > 0:
            return value
    total = parse_total(payload)
    for key in ("limit", "page_size", "pageSize"):
        try:
            page_size = int(payload.get(key) or 0)
        except (TypeError, ValueError):
            page_size = 0
        if total > 0 and page_size > 0:
            return (total + page_size - 1) // page_size
    return 0


@dataclass(frozen=True)
class TVBoxPage:
    items: list[dict[str, Any]]
    total: int
    page_count: int


def parse_list(payload: dict[str, Any]) -> list[dict[str, Any]]:
    value = payload.get("list")
    return [item for item in value if isinstance(item, dict)] if isinstance(value, list) else []


def parse_detail(payload: dict[str, Any]) -> TVBoxItem:
    rows = parse_list(payload)
    if not rows:
        raise TVBoxError("TVBox 站点没有返回详情")
    return parse_item(rows[0])


def parse_item(row: dict[str, Any]) -> TVBoxItem:
    play_from = _string_list(row.get("vod_play_from") or row.get("vod_from"))
    raw_play_url = str(row.get("vod_play_url") or row.get("vod_url") or "")
    episode_groups = parse_episode_groups(play_from, raw_play_url)
    episodes = list(episode_groups[0][1]) if episode_groups else parse_episode_urls(raw_play_url)
    year_text = str(row.get("vod_year") or row.get("year") or "").strip()
    year_match = re.search(r"(19|20)\d{2}", year_text)
    return TVBoxItem(
        remote_id=str(row.get("vod_id") or row.get("id") or "").strip(),
        name=str(row.get("vod_name") or row.get("name") or "").strip(),
        poster_url=str(row.get("vod_pic") or row.get("pic") or "").strip(),
        year=int(year_match.group(0)) if year_match else None,
        remarks=str(row.get("vod_remarks") or row.get("remarks") or "").strip(),
        overview=str(row.get("vod_content") or row.get("content") or "").strip(),
        actors=_string_list(row.get("vod_actor") or row.get("actor")),
        directors=_string_list(row.get("vod_director") or row.get("director")),
        genres=_string_list(row.get("vod_class") or row.get("type_name")),
        play_from=play_from,
        episodes=episodes,
        episode_groups=episode_groups,
    )


def parse_episode_groups(
    play_from: Sequence[str],
    raw: str,
) -> tuple[tuple[str, tuple[TVBoxEpisode, ...]], ...]:
    """Split all CMS ``$$$`` route groups and pair them with ``vod_play_from`` names."""
    groups: list[tuple[str, tuple[TVBoxEpisode, ...]]] = []
    for idx, group in enumerate(raw.split("$$$")):
        episodes: list[TVBoxEpisode] = []
        for token in group.split("#"):
            if "$" in token:
                name, url = token.split("$", 1)
            else:
                name, url = "", token
            name, url = name.strip(), url.strip()
            if not url or not re.match(r"^https?://", url, re.I):
                continue
            episodes.append(TVBoxEpisode(name=name or f"第{len(episodes) + 1}集", url=url))
        if episodes:
            route_name = (
                str(play_from[idx]).strip()
                if idx < len(play_from) and str(play_from[idx]).strip()
                else f"线路{len(groups) + 1}"
            )
            groups.append((route_name, tuple(episodes)))
    return tuple(groups)


def parse_episode_urls(raw: str) -> list[TVBoxEpisode]:
    """Split the CMS ``group$episode`` and ``name#url`` notations."""
    episodes: list[TVBoxEpisode] = []
    for group in raw.split("$$$"):
        for token in group.split("#"):
            if "$" in token:
                name, url = token.split("$", 1)
            else:
                name, url = "", token
            name, url = name.strip(), url.strip()
            if not url or not re.match(r"^https?://", url, re.I):
                continue
            episodes.append(TVBoxEpisode(name=name or f"第{len(episodes) + 1}集", url=url))
        if episodes:
            break
    return episodes


def _string_list(value: Any) -> list[str]:
    if value is None:
        return []
    if isinstance(value, list):
        raw = [str(item) for item in value]
    else:
        raw = re.split(r"[,，/|、]", str(value))
    seen: set[str] = set()
    result: list[str] = []
    for item in raw:
        cleaned = item.strip()
        if cleaned and cleaned.lower() not in seen:
            seen.add(cleaned.lower())
            result.append(cleaned)
    return result


def absolute_url(base_url: str, value: str) -> str:
    parsed = urlsplit(value)
    if parsed.scheme in {"http", "https"}:
        return value
    if not value:
        return ""
    return urljoin(f"{base_url.rstrip('/')}/", value.lstrip("/"))


class TVBoxClient:
    def __init__(
        self,
        settings: Any,
        client: httpx.AsyncClient | None = None,
        *,
        config_url: str | None = None,
        config_json: dict[str, Any] | None = None,
        page_interval_seconds: float = 0.25,
    ):
        self.settings = settings
        self.config_url = (config_url or "").strip()
        self.config_json = config_json
        self.page_interval_seconds = page_interval_seconds
        self._client = client or httpx.AsyncClient(
            follow_redirects=True,
            timeout=httpx.Timeout(20.0, connect=10.0),
            headers={"User-Agent": "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 Chrome/140 Mobile Safari/537.36"},
        )
        self._owns_client = client is None
        self._config: dict[str, Any] | None = None
        self._api: str | None = None
        self._standalone_api = is_cms_api_url(self.config_url)

    async def close(self) -> None:
        if self._owns_client:
            await self._client.aclose()

    async def _load_config(self) -> dict[str, Any]:
        if self._standalone_api:
            self._api = self.config_url
            return {}
        if self._config is not None:
            return self._config
        if self.config_json is not None:
            self._config = self.config_json
        elif self.config_url:
            try:
                response = await self._client.get(self.config_url)
                response.raise_for_status()
                self._config = decode_config_payload(response.content)
            except httpx.HTTPError as exc:
                raise TVBoxError(f"TVBox 配置请求失败: {exc}") from exc
        else:
            raise TVBoxError("缺少 TVBox 配置")
        self._api, _ = parse_site(self._config)
        return self._config

    def _build_action_url(self, action: str, **params: str) -> str:
        base = self._api or self.config_url
        url = normalize_cms_url(base, action=action)
        if not params:
            return url
        extra = "&".join(f"{key}={quote(value)}" for key, value in params.items() if value)
        return f"{url}&{extra}" if extra else url

    async def categories(self) -> list[TVBoxCategory]:
        if self._standalone_api:
            payload = await self._request(normalize_cms_url(self._api or self.config_url, page=1))
            categories = parse_categories(payload)
            if not categories:
                raise TVBoxError("TVBox 站点没有返回分类")
            return categories
        config = await self._load_config()
        categories = parse_categories(config)
        if not categories:
            raise TVBoxError("TVBox 站点没有返回分类")
        return categories

    async def list_page(self, category: str, page: int = 1) -> TVBoxPage:
        await self._load_config()
        payload = await self._request(normalize_cms_url(self._api, category=category, page=page))
        items = parse_list(payload)
        return TVBoxPage(
            items=items,
            total=parse_total(payload),
            page_count=parse_page_count(payload),
        )

    async def list_items(self, category: str, page: int = 1) -> list[dict[str, Any]]:
        return (await self.list_page(category, page)).items

    async def list_items_all(
        self,
        category: str,
        *,
        on_progress: Any | None = None,
    ) -> list[dict[str, Any]]:
        first = await self.list_page(category, page=1)
        items = first.items
        page_count = first.page_count
        if not page_count and first.total and items:
            page_count = (first.total + len(items) - 1) // len(items)
        if on_progress is not None:
            on_progress(1, page_count, len(items))
        for next_page in range(2, max(page_count, 1) + 1):
            if self.page_interval_seconds > 0:
                await asyncio.sleep(self.page_interval_seconds)
            page = await self.list_page(category, page=next_page)
            if not page.items:
                break
            items.extend(page.items)
            if on_progress is not None:
                on_progress(next_page, page_count, len(items))
        return items

    async def detail(self, remote_id: str) -> TVBoxItem:
        await self._load_config()
        url = self._build_action_url("detail", ids=remote_id)
        return parse_detail(await self._request(url))

    async def search(self, query: str) -> list[dict[str, Any]]:
        await self._load_config()
        url = self._build_action_url("detail", wd=query)
        return parse_list(await self._request(url))

    async def search_isolated(
        self,
        query: str,
        *,
        timeout: float = TVBOX_ISOLATED_TIMEOUT_SECONDS,
    ) -> list[dict[str, Any]]:
        """Single-source isolated search with strict 3-5s timeout and no retry backoff."""
        async def _run() -> list[dict[str, Any]]:
            await self._load_config_isolated(timeout=timeout)
            url = self._build_action_url("detail", wd=query)
            return parse_list(await self._request_isolated(url, timeout=timeout))

        try:
            return await asyncio.wait_for(_run(), timeout=timeout)
        except asyncio.TimeoutError as exc:
            raise TVBoxError(f"TVBox 搜索超时 ({timeout:.1f}s)") from exc

    async def detail_isolated(
        self,
        remote_id: str,
        *,
        timeout: float = TVBOX_DETAIL_TIMEOUT_SECONDS,
    ) -> TVBoxItem:
        async def _run() -> TVBoxItem:
            await self._load_config_isolated(timeout=timeout)
            url = self._build_action_url("detail", ids=remote_id)
            return parse_detail(await self._request_isolated(url, timeout=timeout))

        try:
            return await asyncio.wait_for(_run(), timeout=timeout)
        except asyncio.TimeoutError as exc:
            raise TVBoxError(f"TVBox 详情请求超时 ({timeout:.1f}s)") from exc

    async def probe(self, *, timeout: float = TVBOX_ISOLATED_TIMEOUT_SECONDS) -> dict[str, Any]:
        """Measure latency and verify that the configured TVBox endpoint answers validly."""
        started = time.perf_counter()
        try:
            async def _run() -> dict[str, Any]:
                if self._standalone_api:
                    payload = await self._request_isolated(
                        normalize_cms_url(self.config_url, page=1),
                        timeout=timeout,
                    )
                    cats = parse_categories(payload)
                    return {"categories": len(cats), "protocol": "TVBox · CMS API"}
                config = await self._load_config_isolated(timeout=timeout)
                cats = parse_categories(config)
                protocol = "TVBox · CMS API"
                if self._api and not is_cms_api_url(self._api):
                    protocol = "TVBox · 订阅 JSON"
                # Probe the resolved site API once if it is an HTTP endpoint
                if self._api and self._api.lower().startswith("http"):
                    payload = await self._request_isolated(
                        normalize_cms_url(self._api, page=1),
                        timeout=timeout,
                    )
                    if not cats:
                        cats = parse_categories(payload)
                return {"categories": len(cats), "protocol": protocol}

            info = await asyncio.wait_for(_run(), timeout=timeout)
            latency_ms = max(1, int((time.perf_counter() - started) * 1000))
            return {
                "ok": True,
                "status_code": 200,
                "latency_ms": latency_ms,
                "categories_count": info["categories"],
                "protocol": info["protocol"],
                "detail": f"HTTP 200 · 延迟 {latency_ms}ms · {info['protocol']}",
            }
        except asyncio.TimeoutError as exc:
            raise TVBoxError(f"TVBox 站点测速超时 ({timeout:.1f}s)") from exc

    async def _load_config_isolated(self, *, timeout: float) -> dict[str, Any]:
        if self._standalone_api:
            self._api = self.config_url
            return {}
        if self._config is not None:
            return self._config
        if self.config_json is not None:
            self._config = self.config_json
        elif self.config_url:
            try:
                response = await self._client.get(self.config_url, timeout=timeout)
                response.raise_for_status()
                self._config = decode_config_payload(response.content)
            except httpx.HTTPError as exc:
                raise TVBoxError(f"TVBox 配置请求失败: {exc}") from exc
        else:
            raise TVBoxError("缺少 TVBox 配置")
        self._api, _ = parse_site(self._config)
        return self._config

    async def _request_isolated(self, url: str, *, timeout: float) -> dict[str, Any]:
        try:
            response = await self._client.get(url, timeout=timeout)
            response.raise_for_status()
            try:
                return response.json()
            except ValueError:
                return decode_config_payload(response.content)
        except httpx.HTTPError as exc:
            raise TVBoxError(f"TVBox 站点请求失败: {exc}") from exc

    async def resolve(self, remote_id: str, episode_index: int = 0) -> tuple[str, bool]:
        item = await self.detail(remote_id)
        if episode_index < 0 or episode_index >= len(item.episodes):
            raise TVBoxError("TVBox 剧集不存在")
        url = item.episodes[episode_index].url
        parsed = urlsplit(url)
        if parsed.scheme not in {"http", "https"} or not parsed.netloc:
            raise TVBoxError("TVBox 站点没有返回有效的播放链接")
        return url, False

    async def _request(self, url: str) -> dict[str, Any]:
        """Read one CMS response, retrying transient upstream failures.

        Large scans are the first request load this CMS sees. Cloudflare-backed
        hosts answer some pages with 520; a short backoff usually gets through
        without turning one bad page into a failed category.
        """
        last_error: Exception | None = None
        for attempt in range(TVBOX_HTTP_RETRIES):
            try:
                response = await self._client.get(url)
                response.raise_for_status()
                try:
                    return response.json()
                except ValueError:
                    return decode_config_payload(response.content)
            except httpx.HTTPStatusError as exc:
                if exc.response.status_code not in TVBOX_TRANSIENT_STATUS:
                    raise TVBoxError(f"TVBox 站点请求失败: {exc}") from exc
                last_error = exc
            except httpx.HTTPError as exc:
                last_error = exc
            if attempt + 1 < TVBOX_HTTP_RETRIES:
                await asyncio.sleep(min(8.0, 2**attempt))
        raise TVBoxError(f"TVBox 站点请求失败: {last_error}") from last_error
