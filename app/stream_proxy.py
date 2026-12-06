from __future__ import annotations

import ipaddress
import time
from collections.abc import Mapping
from typing import Any
from urllib.parse import urlsplit

import httpx
from fastapi import Request
from fastapi.responses import Response

from app.media_proxy import (
    MediaPlaybackProxy,
    MediaProxyError,
    UnknownPlaybackToken,
    is_hls_url,
)

__all__ = [
    "MediaProxyError",
    "StreamProxyService",
    "UnknownPlaybackToken",
    "is_hls_url",
    "validate_image_proxy_url",
    "validate_proxy_target",
]


def _is_disallowed_host(hostname: str) -> bool:
    host = hostname.strip().lower().rstrip(".")
    if not host:
        return True
    if host in {"localhost", "localhost.localdomain", "ip6-localhost"}:
        return True
    try:
        addr = ipaddress.ip_address(host)
    except ValueError:
        return False
    return (
        addr.is_private
        or addr.is_loopback
        or addr.is_link_local
        or addr.is_multicast
        or addr.is_reserved
        or addr.is_unspecified
    )


def validate_proxy_target(
    url: str,
    *,
    blocked_hosts: frozenset[str] = frozenset(),
    allow_private_hosts: bool = False,
) -> str:
    """Ensure only non-AList external HTTP(S) media streams enter the proxy."""
    raw = str(url or "").strip()
    try:
        parsed = urlsplit(raw)
    except ValueError as exc:
        raise MediaProxyError("流代理地址格式无效") from exc
    if parsed.scheme not in {"http", "https"} or not parsed.netloc:
        raise MediaProxyError("流代理仅支持 HTTP(S) 地址")
    hostname = (parsed.hostname or "").strip().lower()
    if hostname in blocked_hosts:
        raise MediaProxyError("AList 直链禁止走流式代理，请使用 302 直链播放")
    if not allow_private_hosts and _is_disallowed_host(hostname):
        raise MediaProxyError("拒绝代理内网或回环地址")
    return raw


def validate_image_proxy_url(
    url: str,
    *,
    allow_private_hosts: bool = False,
) -> str:
    """Validate target URL before proxying anti-hotlink poster images."""
    raw = str(url or "").strip()
    try:
        parsed = urlsplit(raw)
    except ValueError as exc:
        raise MediaProxyError("图片地址格式无效") from exc
    if parsed.scheme not in {"http", "https"} or not parsed.netloc:
        raise MediaProxyError("图片反代仅支持 HTTP(S) 地址")
    hostname = (parsed.hostname or "").strip().lower()
    if not allow_private_hosts and _is_disallowed_host(hostname):
        raise MediaProxyError("拒绝反代内网图片地址")
    return raw


class StreamProxyService(MediaPlaybackProxy):
    """Streaming 206 Range & M3U8 proxy exclusively for TVBox streams."""

    def __init__(
        self,
        *,
        allow_private_hosts: bool = False,
        client: httpx.AsyncClient | None = None,
        clock: Any = time.monotonic,
    ) -> None:
        super().__init__(client=client, clock=clock)
        self.allow_private_hosts = allow_private_hosts

    def _format_proxy_path(self, token: str) -> str:
        return f"/api/v1/stream/proxy?token={token}"

    def register_tvbox_stream(
        self,
        url: str,
        headers: Mapping[str, str] | None = None,
        *,
        playlist_hint: bool | None = None,
        blocked_hosts: frozenset[str] = frozenset(),
    ) -> str:
        validated = validate_proxy_target(
            url,
            blocked_hosts=blocked_hosts,
            allow_private_hosts=self.allow_private_hosts,
        )
        is_playlist = is_hls_url(validated) if playlist_hint is None else bool(playlist_hint)
        token = self.register(
            validated,
            headers,
            playlist_hint=is_playlist,
        )
        return self._format_proxy_path(token)

    async def handle_stream(self, token: str, request: Request) -> Response:
        return await self.handle(token, request)
