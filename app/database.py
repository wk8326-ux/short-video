from __future__ import annotations

import base64
import hashlib
import json
import os
import posixpath
import random
import re
import secrets
import sqlite3
import threading
import time
from collections.abc import Iterable, Sequence
from typing import Any

from app.movie_metadata import parse_movie_filename


# A directory that keeps failing (AList hiccup, deleted path, oversized listing)
# is retried on later manual scans, but only this many times. Past that budget it
# is skipped for good so one bad directory can never stall an entire library.
SCAN_STEP_MAX_ATTEMPTS = 3
MOVIE_METADATA_ENTITY_TYPES = ("performer", "studio", "genre", "year")


def normalize_metadata_entity_name(value: Any) -> str:
    return " ".join(str(value or "").strip().split()).casefold()

# A series' category is the first folder under the scan root ("短剧", "漫剧",
# "真人剧", …). Rows indexed before the column existed, or folders the
# downloader dropped straight under the root, have no category: they read as
# the short-drama label so the wall never shows an unnamed section. The client
# groups by name, so the label has to be the same wherever a listing is built.
DRAMA_CATEGORY_EXPR = "COALESCE(NULLIF(TRIM(d.category), ''), '短剧')"


def normalize_root_paths(value: Any, *, fallback: str = "/") -> list[str]:
    """Coerce every shape a root list arrives in into clean, unique paths.

    The management screen sends a list, a row written today carries a JSON
    string, and a row written before the column existed only has the single
    ``root_path``. All three end up as the same normalised list, so the
    scanner and the registry never have to ask which one they were handed.
    A pasted multi-line block is accepted too: it is how someone copies two
    folders out of the AList UI.
    """
    candidates: list[Any]
    if isinstance(value, str):
        text = value.strip()
        parsed: Any = None
        if text.startswith("["):
            try:
                parsed = json.loads(text)
            except ValueError:
                parsed = None
        candidates = parsed if isinstance(parsed, list) else text.splitlines()
    elif isinstance(value, (list, tuple, set)):
        candidates = list(value)
    else:
        candidates = []

    roots: list[str] = []
    for candidate in candidates:
        if not isinstance(candidate, str):
            continue
        # A blank entry is a field the caller left alone, not a folder: the
        # client posts both the list and the single legacy path, so one of the
        # two is always empty and must not turn into the server root.
        if not candidate.strip():
            continue
        root = "/" + candidate.strip().strip("/")
        if root not in roots:
            roots.append(root)
    if not roots:
        roots.append("/" + str(fallback).strip().strip("/"))
    return roots


def normalize_excluded_paths(
    value: Any, *, roots: Sequence[str] = ()
) -> list[str]:
    """Normalize source-scoped blacklist paths without inventing a root."""
    candidates: list[Any]
    if isinstance(value, str):
        text = value.strip()
        parsed: Any = None
        if text.startswith("["):
            try:
                parsed = json.loads(text)
            except ValueError:
                parsed = None
        candidates = parsed if isinstance(parsed, list) else text.splitlines()
    elif isinstance(value, (list, tuple, set)):
        candidates = list(value)
    else:
        candidates = []

    normalized_roots = normalize_root_paths(roots) if roots else []
    excluded: list[str] = []
    for candidate in candidates:
        if not isinstance(candidate, str) or not candidate.strip():
            continue
        raw_parts = candidate.strip().replace("\\", "/").split("/")
        if ".." in raw_parts:
            raise ValueError("排除路径不能包含 ..")
        path = "/" + "/".join(part for part in raw_parts if part and part != ".")
        if len(path) > 500:
            raise ValueError("排除路径不能超过 500 个字符")
        if normalized_roots and not any(
            path.startswith(root.rstrip("/") + "/") for root in normalized_roots
        ):
            raise ValueError("排除路径必须位于媒体源根目录之下")
        if path not in excluded:
            excluded.append(path)
    return excluded


def path_is_excluded(path: str, excluded_paths: Sequence[str]) -> bool:
    normalized = "/" + str(path).strip("/")
    return any(
        normalized == excluded.rstrip("/")
        or normalized.startswith(excluded.rstrip("/") + "/")
        for excluded in excluded_paths
    )


class LibraryDatabase:
    def __init__(self, path: str):
        self.path = path
        self._lock = threading.RLock()

    def initialize(self) -> None:
        parent = os.path.dirname(self.path)
        if parent:
            os.makedirs(parent, exist_ok=True)
        with self._connect() as connection:
            connection.executescript(
                """
                PRAGMA journal_mode=WAL;
                PRAGMA synchronous=NORMAL;
                CREATE TABLE IF NOT EXISTS videos (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    path TEXT NOT NULL,
                    name TEXT NOT NULL,
                    size INTEGER NOT NULL DEFAULT 0,
                    modified TEXT,
                    thumb TEXT,
                    active INTEGER NOT NULL DEFAULT 1,
                    hidden INTEGER NOT NULL DEFAULT 0,
                    last_seen TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
                    scan_id TEXT,
                    fast_start TEXT,
                    fast_start_checked_at TEXT,
                    fast_start_detail TEXT,
                    source TEXT NOT NULL DEFAULT 'guangya',
                    author TEXT,
                    duration_seconds REAL,
                    media_format TEXT,
                    media_kind TEXT NOT NULL DEFAULT 'video',
                    metadata_checked_at TEXT,
                    metadata_detail TEXT,
                    UNIQUE(source, path)
                );
                """
            )
            columns = {
                str(row["name"])
                for row in connection.execute("PRAGMA table_info(videos)").fetchall()
            }
            if "fast_start" not in columns:
                connection.execute("ALTER TABLE videos ADD COLUMN fast_start TEXT")
            if "fast_start_checked_at" not in columns:
                connection.execute("ALTER TABLE videos ADD COLUMN fast_start_checked_at TEXT")
            if "fast_start_detail" not in columns:
                connection.execute("ALTER TABLE videos ADD COLUMN fast_start_detail TEXT")
            if "source" not in columns:
                connection.execute(
                    "ALTER TABLE videos ADD COLUMN source TEXT NOT NULL DEFAULT 'guangya'"
                )
            if "author" not in columns:
                connection.execute("ALTER TABLE videos ADD COLUMN author TEXT")
            if "duration_seconds" not in columns:
                connection.execute("ALTER TABLE videos ADD COLUMN duration_seconds REAL")
            if "media_format" not in columns:
                connection.execute("ALTER TABLE videos ADD COLUMN media_format TEXT")
            if "media_kind" not in columns:
                connection.execute(
                    "ALTER TABLE videos ADD COLUMN media_kind TEXT NOT NULL DEFAULT 'video'"
                )
            if "metadata_checked_at" not in columns:
                connection.execute("ALTER TABLE videos ADD COLUMN metadata_checked_at TEXT")
            if "metadata_detail" not in columns:
                connection.execute("ALTER TABLE videos ADD COLUMN metadata_detail TEXT")
            if "hidden" not in columns:
                connection.execute(
                    "ALTER TABLE videos ADD COLUMN hidden INTEGER NOT NULL DEFAULT 0"
                )
            connection.commit()
            if "scan_id" not in columns:
                connection.execute("ALTER TABLE videos ADD COLUMN scan_id TEXT")
            self._migrate_video_path_uniqueness(connection)
            # Short-drama episodes stay ordinary ``videos`` rows so playback,
            # progress and prefetch are untouched; the series they belong to is
            # just a nullable pointer back into ``dramas``.
            video_columns = {
                str(row["name"])
                for row in connection.execute("PRAGMA table_info(videos)").fetchall()
            }
            if "series_id" not in video_columns:
                connection.execute("ALTER TABLE videos ADD COLUMN series_id TEXT")
            for name, definition in (
                ("display_title", "TEXT"),
                ("original_title", "TEXT"),
                ("year", "INTEGER"),
                ("poster_url", "TEXT"),
                ("backdrop_url", "TEXT"),
            ):
                if name not in video_columns:
                    connection.execute(
                        f"ALTER TABLE videos ADD COLUMN {name} {definition}"
                    )
            connection.executescript("""
                CREATE TABLE IF NOT EXISTS media_scan_jobs (
                    id TEXT PRIMARY KEY,
                    source TEXT NOT NULL,
                    marker TEXT NOT NULL,
                    root_path TEXT NOT NULL,
                    excluded_paths TEXT NOT NULL DEFAULT '[]',
                    base_url TEXT NOT NULL,
                    scan_mode TEXT NOT NULL,
                    section TEXT NOT NULL,
                    status TEXT NOT NULL DEFAULT 'queued',
                    error TEXT,
                    attempts INTEGER NOT NULL DEFAULT 0,
                    created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
                    updated_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
                    completed_at TEXT
                );
                CREATE INDEX IF NOT EXISTS idx_media_scan_jobs_source
                    ON media_scan_jobs(source, status, updated_at);
                CREATE TABLE IF NOT EXISTS media_scan_directories (
                    job_id TEXT NOT NULL,
                    kind TEXT NOT NULL DEFAULT 'dir',
                    path TEXT NOT NULL,
                    status TEXT NOT NULL DEFAULT 'pending',
                    attempts INTEGER NOT NULL DEFAULT 0,
                    items INTEGER NOT NULL DEFAULT 0,
                    error TEXT,
                    created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
                    updated_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
                    PRIMARY KEY(job_id, kind, path),
                    FOREIGN KEY(job_id) REFERENCES media_scan_jobs(id) ON DELETE CASCADE
                );
                CREATE INDEX IF NOT EXISTS idx_media_scan_directories_job
                    ON media_scan_directories(job_id, status, path);
            """);
            connection.executescript(
                """
                CREATE TABLE IF NOT EXISTS media_sources (
                    id TEXT PRIMARY KEY,
                    name TEXT NOT NULL,
                    provider TEXT NOT NULL DEFAULT 'alist',
                    base_url TEXT NOT NULL,
                    root_path TEXT NOT NULL,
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
                    updated_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
                    UNIQUE(base_url, root_path, section)
                );
                CREATE INDEX IF NOT EXISTS idx_media_sources_section
                    ON media_sources(section, enabled, name);
                CREATE TABLE IF NOT EXISTS asmr_author_directories (
                    source TEXT NOT NULL,
                    path TEXT NOT NULL,
                    author TEXT NOT NULL,
                    scan_id TEXT,
                    PRIMARY KEY(source, path)
                );
                CREATE INDEX IF NOT EXISTS idx_asmr_author_directories_author
                    ON asmr_author_directories(source, author COLLATE NOCASE);
                CREATE INDEX IF NOT EXISTS idx_videos_active ON videos(active, id);
                CREATE INDEX IF NOT EXISTS idx_videos_modified ON videos(active, modified);
                CREATE INDEX IF NOT EXISTS idx_videos_source_active
                    ON videos(source, active, id);
                CREATE INDEX IF NOT EXISTS idx_videos_source_duration
                    ON videos(source, active, duration_seconds);
                CREATE INDEX IF NOT EXISTS idx_videos_author
                    ON videos(source, active, author, media_kind);
                -- Covering index for the management screen's per-source
                -- aggregate: it answers ``COUNT``/``SUM(size)`` grouped by
                -- source straight from the index. Without it every status
                -- refresh scans the whole 1.08M-row table.
                CREATE INDEX IF NOT EXISTS idx_videos_active_source_size
                    ON videos(active, source, size);
                CREATE TABLE IF NOT EXISTS movies (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    video_id INTEGER NOT NULL UNIQUE,
                    source TEXT NOT NULL,
                    display_title TEXT NOT NULL,
                    normalized_title TEXT NOT NULL,
                    original_title TEXT,
                    year INTEGER,
                    code TEXT,
                    overview TEXT,
                    poster_url TEXT,
                    backdrop_url TEXT,
                    rating REAL,
                    runtime_minutes INTEGER,
                    tmdb_id INTEGER,
                    metadata_provider TEXT,
                    release_date TEXT,
                    match_status TEXT NOT NULL DEFAULT 'pending',
                    match_confidence REAL,
                    scraped_at TEXT,
                    created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
                    updated_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP
                );
                CREATE INDEX IF NOT EXISTS idx_movies_source_title
                    ON movies(source, display_title COLLATE NOCASE);
                CREATE INDEX IF NOT EXISTS idx_movies_match_status
                    ON movies(source, match_status, updated_at);
                -- Covering index for ``movie_metadata_summaries``: the summary
                -- is grouped by source and reads match_status and scraped_at,
                -- so a single ordered scan of this index replaces a grouped
                -- scan of the table.
                CREATE INDEX IF NOT EXISTS idx_movies_source_status_cover
                    ON movies(source, match_status, scraped_at, video_id);
                CREATE TABLE IF NOT EXISTS movie_metadata_entities (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    type TEXT NOT NULL CHECK(type IN ('performer', 'studio', 'genre', 'year')),
                    name TEXT NOT NULL,
                    normalized_name TEXT NOT NULL,
                    UNIQUE(type, normalized_name)
                );
                CREATE INDEX IF NOT EXISTS idx_movie_metadata_entities_type_name
                    ON movie_metadata_entities(type, name COLLATE NOCASE);
                CREATE TABLE IF NOT EXISTS movie_metadata_links (
                    movie_id INTEGER NOT NULL,
                    entity_id INTEGER NOT NULL,
                    position INTEGER NOT NULL DEFAULT 0,
                    PRIMARY KEY(movie_id, entity_id),
                    FOREIGN KEY(movie_id) REFERENCES movies(id) ON DELETE CASCADE,
                    FOREIGN KEY(entity_id) REFERENCES movie_metadata_entities(id) ON DELETE CASCADE
                );
                CREATE INDEX IF NOT EXISTS idx_movie_metadata_links_entity
                    ON movie_metadata_links(entity_id, movie_id);
                CREATE INDEX IF NOT EXISTS idx_videos_series
                    ON videos(series_id, active, id);
                CREATE TABLE IF NOT EXISTS dramas (
                    id TEXT PRIMARY KEY,
                    source TEXT NOT NULL,
                    root_path TEXT NOT NULL,
                    folder TEXT NOT NULL,
                    title TEXT NOT NULL,
                    folder_title TEXT NOT NULL,
                    category TEXT,
                    code TEXT,
                    poster_url TEXT,
                    overview TEXT,
                    tags TEXT,
                    episode_count INTEGER NOT NULL DEFAULT 0,
                    metadata_status TEXT NOT NULL DEFAULT 'pending',
                    scraped_at TEXT,
                    created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
                    updated_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
                    UNIQUE(source, folder)
                );
                CREATE INDEX IF NOT EXISTS idx_dramas_source
                    ON dramas(source, title COLLATE NOCASE);
                CREATE TABLE IF NOT EXISTS deleted_media_sources (
                    id TEXT PRIMARY KEY,
                    section TEXT NOT NULL DEFAULT '',
                    deleted_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP
                );
                -- Where every device left off. One row per media row, keyed by
                -- the row the player actually reports, so "recently played"
                -- needs no per-device bookkeeping and survives a reinstall.
                CREATE TABLE IF NOT EXISTS watch_progress (
                    video_id INTEGER PRIMARY KEY,
                    position_ms INTEGER NOT NULL DEFAULT 0,
                    duration_ms INTEGER NOT NULL DEFAULT 0,
                    completed INTEGER NOT NULL DEFAULT 0,
                    updated_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP
                );
                CREATE INDEX IF NOT EXISTS idx_watch_progress_updated
                    ON watch_progress(updated_at DESC);
                -- Where every device hearted a title. It lives with the
                -- library rather than the phone for the same reason the
                -- playhead does: one account, one list, reinstall-proof.
                CREATE TABLE IF NOT EXISTS movie_favorites (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    video_id INTEGER NOT NULL UNIQUE,
                    created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP
                );
                CREATE INDEX IF NOT EXISTS idx_movie_favorites_recent
                    ON movie_favorites(id DESC);
                CREATE TABLE IF NOT EXISTS media_favorites (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    media_type TEXT NOT NULL,
                    target_id TEXT NOT NULL,
                    created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
                    UNIQUE(media_type, target_id)
                );
                CREATE INDEX IF NOT EXISTS idx_media_favorites_recent
                    ON media_favorites(id DESC);
                CREATE TABLE IF NOT EXISTS app_settings (
                    key TEXT PRIMARY KEY,
                    value TEXT NOT NULL,
                    updated_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP
                );
                -- A poster_url whose host answers 404/502 is not artwork: the
                -- wall paints the same empty placeholder for it as for a row
                -- with no cover at all. The proxy records every failure it
                -- meets here (and deletes the row on the first success), so
                -- "cover first" can rank a dead picture last without spending
                -- a network round trip inside the list query.
                CREATE TABLE IF NOT EXISTS movie_image_failures (
                    url TEXT PRIMARY KEY,
                    failed_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
                    expires_at INTEGER NOT NULL
                );
                CREATE INDEX IF NOT EXISTS idx_movie_image_failures_expiry
                    ON movie_image_failures(expires_at);
                -- TVBox categories are remote paginated collections rather
                -- than filesystem directories. Persisting their last probe
                -- makes a failed or independently rescanned category visible
                -- without reparsing the whole source configuration.
                CREATE TABLE IF NOT EXISTS tvbox_category_snapshots (
                    source_id TEXT NOT NULL,
                    remote_category_id TEXT NOT NULL,
                    name TEXT NOT NULL,
                    upstream_total INTEGER NOT NULL DEFAULT 0,
                    page_count INTEGER NOT NULL DEFAULT 0,
                    item_count INTEGER NOT NULL DEFAULT 0,
                    last_fetched INTEGER,
                    last_error TEXT,
                    PRIMARY KEY(source_id, remote_category_id)
                );
                CREATE INDEX IF NOT EXISTS idx_tvbox_category_snapshots_source
                    ON tvbox_category_snapshots(source_id, last_fetched DESC);
                -- The Android read model follows this append-only log instead
                -- of asking for a complete catalogue on every refresh. The
                -- current row is always looked up when a change is read, so
                -- the log only needs stable ids and the operation.
                CREATE TABLE IF NOT EXISTS catalog_sync_state (
                    id INTEGER PRIMARY KEY CHECK(id = 1),
                    revision INTEGER NOT NULL DEFAULT 0
                );
                INSERT INTO catalog_sync_state(id, revision) VALUES(1, 0)
                ON CONFLICT(id) DO NOTHING;
                CREATE TABLE IF NOT EXISTS catalog_changes (
                    entity_type TEXT NOT NULL,
                    entity_id TEXT NOT NULL,
                    source_id TEXT,
                    operation TEXT NOT NULL CHECK(operation IN ('upsert', 'delete')),
                    revision INTEGER NOT NULL,
                    changed_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
                    PRIMARY KEY(entity_type, entity_id)
                );
                CREATE INDEX IF NOT EXISTS idx_catalog_changes_source_revision
                    ON catalog_changes(source_id, revision);
                CREATE TRIGGER IF NOT EXISTS trg_catalog_videos_insert
                AFTER INSERT ON videos
                BEGIN
                    UPDATE catalog_sync_state SET revision = revision + 1 WHERE id = 1;
                    INSERT INTO catalog_changes(entity_type, entity_id, source_id, operation, revision)
                    VALUES(
                        'media', CAST(NEW.id AS TEXT), NEW.source,
                        CASE WHEN NEW.active = 1 AND NEW.hidden = 0 THEN 'upsert' ELSE 'delete' END,
                        (SELECT revision FROM catalog_sync_state WHERE id = 1)
                    ) ON CONFLICT(entity_type, entity_id) DO UPDATE SET
                        source_id = excluded.source_id, operation = excluded.operation,
                        revision = excluded.revision, changed_at = CURRENT_TIMESTAMP;
                END;
                CREATE TRIGGER IF NOT EXISTS trg_catalog_videos_update
                AFTER UPDATE OF path, name, size, modified, thumb, active, hidden,
                    source, author, duration_seconds, media_format, media_kind,
                    display_title, original_title, year, poster_url, backdrop_url
                    ON videos
                WHEN NEW.path IS NOT OLD.path OR NEW.name IS NOT OLD.name
                    OR NEW.size IS NOT OLD.size OR NEW.modified IS NOT OLD.modified
                    OR NEW.thumb IS NOT OLD.thumb OR NEW.active IS NOT OLD.active
                    OR NEW.hidden IS NOT OLD.hidden OR NEW.source IS NOT OLD.source
                    OR NEW.author IS NOT OLD.author
                    OR NEW.duration_seconds IS NOT OLD.duration_seconds
                    OR NEW.media_format IS NOT OLD.media_format
                    OR NEW.media_kind IS NOT OLD.media_kind
                    OR NEW.display_title IS NOT OLD.display_title
                    OR NEW.original_title IS NOT OLD.original_title
                    OR NEW.year IS NOT OLD.year OR NEW.poster_url IS NOT OLD.poster_url
                    OR NEW.backdrop_url IS NOT OLD.backdrop_url
                BEGIN
                    UPDATE catalog_sync_state SET revision = revision + 1 WHERE id = 1;
                    INSERT INTO catalog_changes(entity_type, entity_id, source_id, operation, revision)
                    VALUES(
                        'media', CAST(NEW.id AS TEXT), NEW.source,
                        CASE WHEN NEW.active = 1 AND NEW.hidden = 0 THEN 'upsert' ELSE 'delete' END,
                        (SELECT revision FROM catalog_sync_state WHERE id = 1)
                    ) ON CONFLICT(entity_type, entity_id) DO UPDATE SET
                        source_id = excluded.source_id, operation = excluded.operation,
                        revision = excluded.revision, changed_at = CURRENT_TIMESTAMP;
                END;
                CREATE TRIGGER IF NOT EXISTS trg_catalog_videos_delete
                AFTER DELETE ON videos
                BEGIN
                    UPDATE catalog_sync_state SET revision = revision + 1 WHERE id = 1;
                    INSERT INTO catalog_changes(entity_type, entity_id, source_id, operation, revision)
                    VALUES('media', CAST(OLD.id AS TEXT), OLD.source, 'delete',
                        (SELECT revision FROM catalog_sync_state WHERE id = 1))
                    ON CONFLICT(entity_type, entity_id) DO UPDATE SET
                        source_id = excluded.source_id, operation = excluded.operation,
                        revision = excluded.revision, changed_at = CURRENT_TIMESTAMP;
                END;
                CREATE TRIGGER IF NOT EXISTS trg_catalog_movies_insert
                AFTER INSERT ON movies
                BEGIN
                    UPDATE catalog_sync_state SET revision = revision + 1 WHERE id = 1;
                    INSERT INTO catalog_changes(entity_type, entity_id, source_id, operation, revision)
                    VALUES('movie', CAST(NEW.id AS TEXT), NEW.source, 'upsert',
                        (SELECT revision FROM catalog_sync_state WHERE id = 1))
                    ON CONFLICT(entity_type, entity_id) DO UPDATE SET
                        source_id = excluded.source_id, operation = excluded.operation,
                        revision = excluded.revision, changed_at = CURRENT_TIMESTAMP;
                END;
                CREATE TRIGGER IF NOT EXISTS trg_catalog_movies_update
                AFTER UPDATE ON movies
                WHEN NEW.source IS NOT OLD.source
                    OR NEW.display_title IS NOT OLD.display_title
                    OR NEW.normalized_title IS NOT OLD.normalized_title
                    OR NEW.original_title IS NOT OLD.original_title
                    OR NEW.year IS NOT OLD.year OR NEW.code IS NOT OLD.code
                    OR NEW.overview IS NOT OLD.overview
                    OR NEW.poster_url IS NOT OLD.poster_url
                    OR NEW.backdrop_url IS NOT OLD.backdrop_url
                    OR NEW.rating IS NOT OLD.rating
                    OR NEW.runtime_minutes IS NOT OLD.runtime_minutes
                    OR NEW.metadata_provider IS NOT OLD.metadata_provider
                    OR NEW.release_date IS NOT OLD.release_date
                    OR NEW.match_status IS NOT OLD.match_status
                    OR NEW.match_confidence IS NOT OLD.match_confidence
                BEGIN
                    UPDATE catalog_sync_state SET revision = revision + 1 WHERE id = 1;
                    INSERT INTO catalog_changes(entity_type, entity_id, source_id, operation, revision)
                    VALUES('movie', CAST(NEW.id AS TEXT), NEW.source, 'upsert',
                        (SELECT revision FROM catalog_sync_state WHERE id = 1))
                    ON CONFLICT(entity_type, entity_id) DO UPDATE SET
                        source_id = excluded.source_id, operation = excluded.operation,
                        revision = excluded.revision, changed_at = CURRENT_TIMESTAMP;
                END;
                CREATE TRIGGER IF NOT EXISTS trg_catalog_movies_delete
                AFTER DELETE ON movies
                BEGIN
                    UPDATE catalog_sync_state SET revision = revision + 1 WHERE id = 1;
                    INSERT INTO catalog_changes(entity_type, entity_id, source_id, operation, revision)
                    VALUES('movie', CAST(OLD.id AS TEXT), OLD.source, 'delete',
                        (SELECT revision FROM catalog_sync_state WHERE id = 1))
                    ON CONFLICT(entity_type, entity_id) DO UPDATE SET
                        source_id = excluded.source_id, operation = excluded.operation,
                        revision = excluded.revision, changed_at = CURRENT_TIMESTAMP;
                END;
                CREATE TRIGGER IF NOT EXISTS trg_catalog_movie_metadata_links_insert
                AFTER INSERT ON movie_metadata_links
                BEGIN
                    UPDATE catalog_sync_state SET revision = revision + 1 WHERE id = 1;
                    INSERT INTO catalog_changes(entity_type, entity_id, source_id, operation, revision)
                    SELECT 'movie', CAST(m.id AS TEXT), m.source, 'upsert',
                        (SELECT revision FROM catalog_sync_state WHERE id = 1)
                    FROM movies m WHERE m.id = NEW.movie_id
                    ON CONFLICT(entity_type, entity_id) DO UPDATE SET
                        source_id = excluded.source_id, operation = excluded.operation,
                        revision = excluded.revision, changed_at = CURRENT_TIMESTAMP;
                END;
                CREATE TRIGGER IF NOT EXISTS trg_catalog_movie_metadata_links_delete
                AFTER DELETE ON movie_metadata_links
                BEGIN
                    UPDATE catalog_sync_state SET revision = revision + 1 WHERE id = 1;
                    INSERT INTO catalog_changes(entity_type, entity_id, source_id, operation, revision)
                    SELECT 'movie', CAST(m.id AS TEXT), m.source, 'upsert',
                        (SELECT revision FROM catalog_sync_state WHERE id = 1)
                    FROM movies m WHERE m.id = OLD.movie_id
                    ON CONFLICT(entity_type, entity_id) DO UPDATE SET
                        source_id = excluded.source_id, operation = excluded.operation,
                        revision = excluded.revision, changed_at = CURRENT_TIMESTAMP;
                END;
                CREATE TRIGGER IF NOT EXISTS trg_catalog_dramas_insert
                AFTER INSERT ON dramas
                BEGIN
                    UPDATE catalog_sync_state SET revision = revision + 1 WHERE id = 1;
                    INSERT INTO catalog_changes(entity_type, entity_id, source_id, operation, revision)
                    VALUES('drama', NEW.id, NEW.source, 'upsert',
                        (SELECT revision FROM catalog_sync_state WHERE id = 1))
                    ON CONFLICT(entity_type, entity_id) DO UPDATE SET
                        source_id = excluded.source_id, operation = excluded.operation,
                        revision = excluded.revision, changed_at = CURRENT_TIMESTAMP;
                END;
                CREATE TRIGGER IF NOT EXISTS trg_catalog_dramas_update
                AFTER UPDATE ON dramas
                WHEN NEW.source IS NOT OLD.source OR NEW.folder IS NOT OLD.folder
                    OR NEW.title IS NOT OLD.title OR NEW.folder_title IS NOT OLD.folder_title
                    OR NEW.category IS NOT OLD.category OR NEW.code IS NOT OLD.code
                    OR NEW.poster_url IS NOT OLD.poster_url
                    OR NEW.overview IS NOT OLD.overview OR NEW.tags IS NOT OLD.tags
                    OR NEW.episode_count IS NOT OLD.episode_count
                    OR NEW.metadata_status IS NOT OLD.metadata_status
                BEGIN
                    UPDATE catalog_sync_state SET revision = revision + 1 WHERE id = 1;
                    INSERT INTO catalog_changes(entity_type, entity_id, source_id, operation, revision)
                    VALUES('drama', NEW.id, NEW.source, 'upsert',
                        (SELECT revision FROM catalog_sync_state WHERE id = 1))
                    ON CONFLICT(entity_type, entity_id) DO UPDATE SET
                        source_id = excluded.source_id, operation = excluded.operation,
                        revision = excluded.revision, changed_at = CURRENT_TIMESTAMP;
                END;
                CREATE TRIGGER IF NOT EXISTS trg_catalog_dramas_delete
                AFTER DELETE ON dramas
                BEGIN
                    UPDATE catalog_sync_state SET revision = revision + 1 WHERE id = 1;
                    INSERT INTO catalog_changes(entity_type, entity_id, source_id, operation, revision)
                    VALUES('drama', OLD.id, OLD.source, 'delete',
                        (SELECT revision FROM catalog_sync_state WHERE id = 1))
                    ON CONFLICT(entity_type, entity_id) DO UPDATE SET
                        source_id = excluded.source_id, operation = excluded.operation,
                        revision = excluded.revision, changed_at = CURRENT_TIMESTAMP;
                END;
                CREATE TRIGGER IF NOT EXISTS trg_catalog_sources_insert
                AFTER INSERT ON media_sources
                BEGIN
                    UPDATE catalog_sync_state SET revision = revision + 1 WHERE id = 1;
                    INSERT INTO catalog_changes(entity_type, entity_id, source_id, operation, revision)
                    VALUES('source', NEW.id, NEW.id, 'upsert',
                        (SELECT revision FROM catalog_sync_state WHERE id = 1))
                    ON CONFLICT(entity_type, entity_id) DO UPDATE SET
                        source_id = excluded.source_id, operation = excluded.operation,
                        revision = excluded.revision, changed_at = CURRENT_TIMESTAMP;
                END;
                CREATE TRIGGER IF NOT EXISTS trg_catalog_sources_update
                AFTER UPDATE ON media_sources
                WHEN NEW.name IS NOT OLD.name OR NEW.provider IS NOT OLD.provider
                    OR NEW.base_url IS NOT OLD.base_url OR NEW.root_path IS NOT OLD.root_path
                    OR NEW.excluded_paths IS NOT OLD.excluded_paths
                    OR NEW.section IS NOT OLD.section OR NEW.scan_mode IS NOT OLD.scan_mode
                    OR NEW.enabled IS NOT OLD.enabled
                    OR NEW.parent_source_id IS NOT OLD.parent_source_id
                    OR NEW.virtual_category_id IS NOT OLD.virtual_category_id
                    OR NEW.virtual_category_name IS NOT OLD.virtual_category_name
                    OR NEW.virtual_category_type IS NOT OLD.virtual_category_type
                BEGIN
                    UPDATE catalog_sync_state SET revision = revision + 1 WHERE id = 1;
                    INSERT INTO catalog_changes(entity_type, entity_id, source_id, operation, revision)
                    VALUES('source', NEW.id, NEW.id, 'upsert',
                        (SELECT revision FROM catalog_sync_state WHERE id = 1))
                    ON CONFLICT(entity_type, entity_id) DO UPDATE SET
                        source_id = excluded.source_id, operation = excluded.operation,
                        revision = excluded.revision, changed_at = CURRENT_TIMESTAMP;
                END;
                CREATE TRIGGER IF NOT EXISTS trg_catalog_sources_delete
                AFTER DELETE ON media_sources
                BEGIN
                    UPDATE catalog_sync_state SET revision = revision + 1 WHERE id = 1;
                    INSERT INTO catalog_changes(entity_type, entity_id, source_id, operation, revision)
                    VALUES('source', OLD.id, OLD.id, 'delete',
                        (SELECT revision FROM catalog_sync_state WHERE id = 1))
                    ON CONFLICT(entity_type, entity_id) DO UPDATE SET
                        source_id = excluded.source_id, operation = excluded.operation,
                        revision = excluded.revision, changed_at = CURRENT_TIMESTAMP;
                END;
                """
            )
            # Source table migrations rebuild the table to add virtual-library
            # and multi-root columns. Recreate its sync triggers only after
            # those migrations so SQLite does not carry trigger references to
            # columns that do not exist in the legacy schema.
            connection.executescript(
                """
                DROP TRIGGER IF EXISTS trg_catalog_sources_insert;
                DROP TRIGGER IF EXISTS trg_catalog_sources_update;
                DROP TRIGGER IF EXISTS trg_catalog_sources_delete;
                """
            )
            deleted_source_columns = {
                str(row["name"])
                for row in connection.execute(
                    "PRAGMA table_info(deleted_media_sources)"
                ).fetchall()
            }
            if "section" not in deleted_source_columns:
                connection.execute(
                    "ALTER TABLE deleted_media_sources ADD COLUMN section TEXT NOT NULL DEFAULT ''"
                )
            self._migrate_media_source_roots(connection)
            self._migrate_media_source_order(connection)
            self._migrate_tvbox_virtual_sources(connection)
            self._migrate_excluded_paths(connection)
            self._migrate_source_health_columns(connection)
            self._backfill_asmr_author_directories(connection)
            connection.executescript(
                """
                CREATE TRIGGER IF NOT EXISTS trg_catalog_sources_insert
                AFTER INSERT ON media_sources
                BEGIN
                    UPDATE catalog_sync_state SET revision = revision + 1 WHERE id = 1;
                    INSERT INTO catalog_changes(entity_type, entity_id, source_id, operation, revision)
                    VALUES('source', NEW.id, NEW.id, 'upsert',
                        (SELECT revision FROM catalog_sync_state WHERE id = 1))
                    ON CONFLICT(entity_type, entity_id) DO UPDATE SET
                        source_id = excluded.source_id, operation = excluded.operation,
                        revision = excluded.revision, changed_at = CURRENT_TIMESTAMP;
                END;
                CREATE TRIGGER IF NOT EXISTS trg_catalog_sources_update
                AFTER UPDATE ON media_sources
                WHEN NEW.name IS NOT OLD.name OR NEW.provider IS NOT OLD.provider
                    OR NEW.base_url IS NOT OLD.base_url OR NEW.root_path IS NOT OLD.root_path
                    OR NEW.root_paths IS NOT OLD.root_paths
                    OR NEW.excluded_paths IS NOT OLD.excluded_paths
                    OR NEW.section IS NOT OLD.section OR NEW.scan_mode IS NOT OLD.scan_mode
                    OR NEW.enabled IS NOT OLD.enabled
                    OR NEW.parent_source_id IS NOT OLD.parent_source_id
                    OR NEW.virtual_category_id IS NOT OLD.virtual_category_id
                    OR NEW.virtual_category_name IS NOT OLD.virtual_category_name
                    OR NEW.virtual_category_type IS NOT OLD.virtual_category_type
                BEGIN
                    UPDATE catalog_sync_state SET revision = revision + 1 WHERE id = 1;
                    INSERT INTO catalog_changes(entity_type, entity_id, source_id, operation, revision)
                    VALUES('source', NEW.id, NEW.id, 'upsert',
                        (SELECT revision FROM catalog_sync_state WHERE id = 1))
                    ON CONFLICT(entity_type, entity_id) DO UPDATE SET
                        source_id = excluded.source_id, operation = excluded.operation,
                        revision = excluded.revision, changed_at = CURRENT_TIMESTAMP;
                END;
                CREATE TRIGGER IF NOT EXISTS trg_catalog_sources_delete
                AFTER DELETE ON media_sources
                BEGIN
                    UPDATE catalog_sync_state SET revision = revision + 1 WHERE id = 1;
                    INSERT INTO catalog_changes(entity_type, entity_id, source_id, operation, revision)
                    VALUES('source', OLD.id, OLD.id, 'delete',
                        (SELECT revision FROM catalog_sync_state WHERE id = 1))
                    ON CONFLICT(entity_type, entity_id) DO UPDATE SET
                        source_id = excluded.source_id, operation = excluded.operation,
                        revision = excluded.revision, changed_at = CURRENT_TIMESTAMP;
                END;
                """
            )
            connection.execute(
                """
                INSERT INTO media_favorites(media_type, target_id, created_at)
                SELECT 'movie', CAST(m.id AS TEXT), f.created_at
                FROM movie_favorites f
                JOIN movies m ON m.video_id = f.video_id
                ON CONFLICT(media_type, target_id) DO NOTHING
                """
            )
            connection.commit()

            movie_columns = {
                str(row["name"])
                for row in connection.execute("PRAGMA table_info(movies)").fetchall()
            }
            for name, definition in (
                ("metadata_provider", "TEXT"),
                ("release_date", "TEXT"),
                ("code", "TEXT"),
                # Mirrors the unexpired rows of ``movie_image_failures`` onto
                # the movie that declares the URL, so the wall's "cover first"
                # order is a single-table expression SQLite can read from an
                # index. The column starts NULL for every existing row, which
                # is what "no recorded failure" means.
                ("cover_failed_until", "INTEGER"),
            ):
                if name not in movie_columns:
                    connection.execute(f"ALTER TABLE movies ADD COLUMN {name} {definition}")
            # The relationship tables are the new source of truth. SQLite can
            # drop these retired columns in place, so an upgraded database does
            # not keep two competing metadata contracts around.
            for name in ("genres", "performers", "studio"):
                if name in movie_columns:
                    connection.execute(f"ALTER TABLE movies DROP COLUMN {name}")
            self._ensure_movie_order_indexes(connection)
            connection.executescript(
                """
                CREATE TABLE IF NOT EXISTS favorites (
                    item_id TEXT PRIMARY KEY,
                    title TEXT NOT NULL,
                    poster_url TEXT NOT NULL DEFAULT '',
                    category TEXT NOT NULL DEFAULT '电影',
                    year INTEGER,
                    rating REAL NOT NULL DEFAULT 0,
                    quality_tag TEXT NOT NULL DEFAULT '',
                    meta_json TEXT NOT NULL DEFAULT '{}',
                    created_at INTEGER NOT NULL
                );
                CREATE INDEX IF NOT EXISTS idx_favorites_created
                    ON favorites(created_at DESC);
                CREATE TABLE IF NOT EXISTS watch_history (
                    item_id TEXT PRIMARY KEY,
                    title TEXT NOT NULL,
                    poster_url TEXT NOT NULL DEFAULT '',
                    category TEXT NOT NULL DEFAULT '电影',
                    episode INTEGER NOT NULL DEFAULT 1,
                    episodes_count INTEGER NOT NULL DEFAULT 1,
                    position_sec REAL NOT NULL DEFAULT 0,
                    duration_sec REAL NOT NULL DEFAULT 0,
                    route_id TEXT,
                    meta_json TEXT NOT NULL DEFAULT '{}',
                    updated_at INTEGER NOT NULL
                );
                CREATE INDEX IF NOT EXISTS idx_watch_history_updated
                    ON watch_history(updated_at DESC);
                """
            )
            connection.commit()

    def catalog_revision(self) -> int:
        with self._lock, self._connect() as connection:
            row = connection.execute(
                "SELECT revision FROM catalog_sync_state WHERE id = 1"
            ).fetchone()
        return int(row["revision"] or 0)

    def catalog_changes_since(
        self,
        cursor: int = 0,
        *,
        source_id: str | None = None,
        limit: int = 500,
    ) -> tuple[list[dict[str, Any]], int]:
        """Return a consistent page of latest entity changes and high-water mark.

        Scans can touch the same row several times while metadata is filled in.
        Only the latest state of each entity is stored, keeping this table
        bounded by catalogue size. The revision and page share one SQLite read
        snapshot so concurrent writes cannot advance the cursor past an unseen
        change.
        """
        bounded_limit = max(1, min(int(limit), 1000))
        with self._lock, self._connect() as connection:
            connection.execute("BEGIN")
            high_water = int(connection.execute(
                "SELECT revision FROM catalog_sync_state WHERE id = 1"
            ).fetchone()[0])
            source_filter = "AND source_id = ?" if source_id else ""
            params: list[Any] = [max(0, int(cursor))]
            if source_id:
                params.append(source_id)
            params.append(bounded_limit)
            rows = connection.execute(
                f"""
                SELECT c.revision, c.entity_type, c.entity_id, c.source_id,
                       c.operation, c.changed_at
                FROM catalog_changes c
                WHERE c.revision > ? {source_filter}
                ORDER BY c.revision
                LIMIT ?
                """,
                params,
            ).fetchall()
            connection.commit()
        return [dict(row) for row in rows], high_water

    def catalog_media_page(
        self,
        *,
        section: str,
        sources: Sequence[str],
        limit: int = 500,
        offset: int = 0,
        duration_boundary: float = 180.0,
    ) -> list[dict[str, Any]]:
        """Read a bounded base-index page for the mobile sync bootstrap."""
        page_limit = max(1, min(int(limit), 1000))
        page_offset = max(0, int(offset))
        source_clause, source_params = self._sources_clause(sources)
        if section in {"short", "long", "asmr"}:
            conditions = ["v.active = 1", source_clause]
            params: list[Any] = list(source_params)
            if section == "short":
                conditions.append("v.duration_seconds < ?")
                params.append(float(duration_boundary))
            elif section == "long":
                conditions.append("v.duration_seconds >= ?")
                params.append(float(duration_boundary))
            else:
                conditions.append("v.author IS NOT NULL AND TRIM(v.author) <> ''")
            query = f"""
                SELECT v.id, v.source, v.path, v.name, v.size, v.modified, v.thumb,
                       v.author, v.duration_seconds, v.media_format, v.media_kind
                FROM videos v
                WHERE {' AND '.join(conditions)}
                ORDER BY v.id
                LIMIT ? OFFSET ?
            """
            params.extend([page_limit, page_offset])
        elif section == "movie":
            movie_clause = source_clause.replace("source IN", "m.source IN")
            query = f"""
                SELECT m.id, m.video_id, m.source, m.display_title, m.original_title,
                       m.normalized_title, m.code, m.year, m.overview, m.poster_url,
                       m.backdrop_url, m.release_date, m.metadata_provider,
                       m.match_status, m.match_confidence, v.path, v.name, v.size,
                       v.modified, v.thumb, v.duration_seconds, v.media_format,
                       v.media_kind
                FROM movies m
                JOIN videos v ON v.id = m.video_id AND v.active = 1
                WHERE {movie_clause}
                ORDER BY m.id
                LIMIT ? OFFSET ?
            """
            params = [*source_params, page_limit, page_offset]
        elif section == "drama":
            drama_clause = source_clause.replace("source IN", "d.source IN")
            query = f"""
                SELECT d.*
                FROM dramas d
                WHERE d.episode_count > 0 AND {drama_clause}
                ORDER BY d.id
                LIMIT ? OFFSET ?
            """
            params = [*source_params, page_limit, page_offset]
        else:
            raise ValueError("Unsupported sync section")
        with self._lock, self._connect() as connection:
            rows = connection.execute(query, params).fetchall()
            result = [dict(row) for row in rows]
            if section == "movie" and result:
                entities_by_movie = self._movie_metadata_entities_for_ids(
                    connection,
                    [int(row["id"]) for row in result],
                )
                for row in result:
                    row["metadata_entities"] = entities_by_movie.get(
                        int(row["id"]),
                        {entity_type: [] for entity_type in MOVIE_METADATA_ENTITY_TYPES},
                    )
        return result

    @staticmethod
    def _movie_metadata_entities_for_ids(
        connection: sqlite3.Connection,
        movie_ids: Sequence[int],
    ) -> dict[int, dict[str, list[dict[str, Any]]]]:
        """Read metadata for one sync page without an N+1 query per movie."""
        ids = [int(movie_id) for movie_id in movie_ids]
        if not ids:
            return {}
        placeholders = ",".join("?" for _ in ids)
        grouped = {
            movie_id: {entity_type: [] for entity_type in MOVIE_METADATA_ENTITY_TYPES}
            for movie_id in ids
        }
        rows = connection.execute(
            f"""
            SELECT l.movie_id, e.id, e.type, e.name, l.position
            FROM movie_metadata_links l
            JOIN movie_metadata_entities e ON e.id = l.entity_id
            WHERE l.movie_id IN ({placeholders})
            GROUP BY l.movie_id, e.id, e.type, e.name, l.position
            ORDER BY l.movie_id,
                     CASE e.type
                         WHEN 'year' THEN 0 WHEN 'studio' THEN 1
                         WHEN 'genre' THEN 2 ELSE 3 END,
                     l.position, e.id
            """,
            ids,
        ).fetchall()

        # Counting every movie linked to every entity in the page used to join
        # the complete metadata graph before grouping it. On the production
        # catalogue that can spill into the small container temp filesystem.
        # First collect only the entity ids present on this page, then count
        # active movies for that bounded set in a separate indexed query.
        entity_ids = sorted({int(row["id"]) for row in rows})
        counts: dict[int, int] = {}
        if entity_ids:
            entity_placeholders = ",".join("?" for _ in entity_ids)
            count_rows = connection.execute(
                f"""
                SELECT l.entity_id, COUNT(DISTINCT l.movie_id) AS movie_count
                FROM movie_metadata_links l
                JOIN movies linked_movie ON linked_movie.id = l.movie_id
                JOIN videos linked_video
                    ON linked_video.id = linked_movie.video_id AND linked_video.active = 1
                WHERE l.entity_id IN ({entity_placeholders})
                GROUP BY l.entity_id
                """,
                entity_ids,
            ).fetchall()
            counts = {
                int(row["entity_id"]): int(row["movie_count"] or 0)
                for row in count_rows
            }
        for row in rows:
            movie_id = int(row["movie_id"])
            grouped.setdefault(
                movie_id,
                {entity_type: [] for entity_type in MOVIE_METADATA_ENTITY_TYPES},
            )[str(row["type"])].append(
                {
                    "id": int(row["id"]),
                    "type": str(row["type"]),
                    "name": str(row["name"]),
                    "movie_count": counts.get(int(row["id"]), 0),
                }
            )
        return grouped

    def catalog_entity(self, entity_type: str, entity_id: str) -> dict[str, Any] | None:
        """Resolve one change-log entry without exposing source credentials."""
        if entity_type == "media":
            try:
                return self.get_video(int(entity_id))
            except (TypeError, ValueError):
                return None
        if entity_type == "movie":
            try:
                return self.get_movie(int(entity_id), with_entities=True)
            except (TypeError, ValueError):
                return None
        if entity_type == "drama":
            return self.get_drama(entity_id)
        if entity_type == "source":
            return self.get_media_source(entity_id)
        return None

    def get_deleted_media_source(self, source_id: str) -> dict[str, Any] | None:
        with self._lock, self._connect() as connection:
            row = connection.execute(
                "SELECT id, section FROM deleted_media_sources WHERE id = ?",
                (source_id,),
            ).fetchone()
        return dict(row) if row else None

    @staticmethod
    def _ensure_movie_order_indexes(connection: sqlite3.Connection) -> None:
        """Create the indexes used by the movie wall and manager counts.

        ``CREATE INDEX IF NOT EXISTS`` cannot notice that an index of the same
        name was built from an older expression, and an index that no longer
        matches the ORDER BY is worse than no index at all: the planner keeps
        it and every wall page falls back to a temp sort over 858k rows. So the
        cover index is rebuilt whenever its definition has drifted.
        """
        cover_expression = (
            "(CASE WHEN (LOWER(COALESCE(poster_url, '')) <> '' "
            "OR LOWER(COALESCE(backdrop_url, '')) <> '') "
            "AND cover_failed_until IS NULL THEN 0 ELSE 1 END)"
        )
        existing = connection.execute(
            "SELECT sql FROM sqlite_master WHERE type = 'index' AND name = ?",
            ("idx_movies_cover_order",),
        ).fetchone()
        if existing is None or "cover_failed_until" not in str(existing["sql"] or ""):
            connection.execute("DROP INDEX IF EXISTS idx_movies_cover_order")
            connection.execute(
                f"""
                CREATE INDEX idx_movies_cover_order
                    ON movies({cover_expression}, display_title COLLATE NOCASE, year, id)
                """
            )
        connection.execute(
            """
            CREATE INDEX IF NOT EXISTS idx_movies_title_order
                ON movies(display_title COLLATE NOCASE, year, id)
            """
        )
        # A source-scoped wall is the normal path for the UI. The global order
        # indexes above are correct for an unscoped wall, but walking one of
        # them and rejecting rows from a 70k-row source can still scan the
        # whole catalogue before it reaches a deep page. Put source first so
        # SQLite can seek directly into the selected library.
        connection.execute(
            f"""
            CREATE INDEX IF NOT EXISTS idx_movies_src_cover_order
                ON movies(source, {cover_expression}, display_title COLLATE NOCASE, year, id)
            """
        )
        connection.execute(
            """
            CREATE INDEX IF NOT EXISTS idx_movies_src_title_order
                ON movies(source, display_title COLLATE NOCASE, year, id)
            """
        )
        # This expression is also used by the cover failure stamp. Keeping it
        # indexed makes a single broken artwork URL update its affected rows
        # without walking the whole movie table.
        connection.execute(
            """
            CREATE INDEX IF NOT EXISTS idx_movies_effective_cover
                ON movies(
                    (CASE WHEN TRIM(COALESCE(poster_url, '')) <> ''
                          THEN poster_url ELSE backdrop_url END)
                )
            """
        )
        connection.execute(
            """
            CREATE INDEX IF NOT EXISTS idx_movies_source_count
                ON movies(source)
            """
        )
        # The expiry sweep and the stamping updates both look for rows that
        # carry a verdict, which is a handful out of 858k: a partial index
        # keeps those lookups proportional to the number of broken covers.
        connection.execute(
            """
            CREATE INDEX IF NOT EXISTS idx_movies_cover_failed_until
                ON movies(cover_failed_until) WHERE cover_failed_until IS NOT NULL
            """
        )

    @staticmethod
    def _migrate_media_source_roots(connection: sqlite3.Connection) -> None:
        """Let one media source summarise several root folders.

        A library that is spread over more than one directory (an active
        downloader folder plus an archive, say) used to require one source per
        folder, which then showed up as unrelated sections on the wall. The
        table is rebuilt instead of altered because the single-root UNIQUE
        constraint no longer describes the data: two sources may share a first
        root as long as their full root lists differ. ``root_path`` keeps
        holding the first root so readers that predate this column, and rows
        that only ever had one, keep working unchanged.
        """
        columns = {
            str(row["name"])
            for row in connection.execute("PRAGMA table_info(media_sources)").fetchall()
        }
        if not columns or "root_paths" in columns:
            return
        rows = [
            dict(row)
            for row in connection.execute("SELECT * FROM media_sources").fetchall()
        ]
        connection.executescript(
            """
            ALTER TABLE media_sources RENAME TO media_sources_legacy;
            CREATE TABLE media_sources (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                provider TEXT NOT NULL DEFAULT 'alist',
                base_url TEXT NOT NULL,
                root_path TEXT NOT NULL,
                root_paths TEXT NOT NULL DEFAULT '[]',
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
                created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
                updated_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
                config_json TEXT,
                UNIQUE(base_url, root_paths, section)
            );
            """
        )
        connection.executemany(
            """
            INSERT INTO media_sources(
                id, name, provider, base_url, root_path, root_paths, section,
                scan_mode, anonymous, token, username, password, enabled,
                last_scan_success, last_scan_error, directories,
                created_at, updated_at
            )
            VALUES(
                :id, :name, :provider, :base_url, :root_path, :root_paths, :section,
                :scan_mode, :anonymous, :token, :username, :password, :enabled,
                :last_scan_success, :last_scan_error, :directories,
                :created_at, :updated_at
            )
            """,
            [
                {**row, "root_paths": json.dumps([str(row["root_path"])])}
                for row in rows
            ],
        )
        connection.executescript(
            """
            DROP TABLE media_sources_legacy;
            CREATE INDEX IF NOT EXISTS idx_media_sources_section
                ON media_sources(section, enabled, name);
            """
        )

    @staticmethod
    def _migrate_media_source_order(connection: sqlite3.Connection) -> None:
        """Give every library a place in a user-controlled order.

        The management screen lets a library be dragged above another one, and
        the wall renders its sections in the same order, so the position has to
        outlive the process rather than being a client-side arrangement. New
        rows keep the column default and sort last inside their section,
        which is where an added library used to land anyway.
        """
        columns = {
            str(row["name"])
            for row in connection.execute("PRAGMA table_info(media_sources)").fetchall()
        }
        if not columns or "sort_order" in columns:
            return
        connection.execute(
            "ALTER TABLE media_sources ADD COLUMN sort_order INTEGER NOT NULL DEFAULT 0"
        )
        rows = connection.execute(
            "SELECT id, section, created_at FROM media_sources ORDER BY section, created_at, id"
        ).fetchall()
        section_order: dict[str, int] = {}
        updates = []
        for row in rows:
            section = str(row["section"])
            next_order = section_order.get(section, 0)
            section_order[section] = next_order + 1
            updates.append((next_order, int(row["id"])))
        connection.executemany(
            "UPDATE media_sources SET sort_order = ? WHERE id = ?", updates
        )
        connection.commit()

    @staticmethod
    def _migrate_tvbox_virtual_sources(connection: sqlite3.Connection) -> None:
        """Give TVBox categories their own virtual library identity."""
        columns = {
            str(row["name"])
            for row in connection.execute("PRAGMA table_info(media_sources)").fetchall()
        }
        for name, definition in (
            ("parent_source_id", "TEXT"),
            ("virtual_category_id", "TEXT"),
            ("virtual_category_name", "TEXT"),
            ("virtual_category_type", "TEXT"),
            ("config_json", "TEXT"),
        ):
            if name not in columns:
                connection.execute(
                    f"ALTER TABLE media_sources ADD COLUMN {name} {definition}"
                )
        connection.commit()

    @staticmethod
    def _migrate_excluded_paths(connection: sqlite3.Connection) -> None:
        for table in ("media_sources", "media_scan_jobs"):
            columns = {
                str(row["name"])
                for row in connection.execute(f"PRAGMA table_info({table})").fetchall()
            }
            if columns and "excluded_paths" not in columns:
                connection.execute(
                    f"ALTER TABLE {table} ADD COLUMN excluded_paths TEXT NOT NULL DEFAULT '[]'"
                )
        connection.commit()

    @staticmethod
    def _migrate_source_health_columns(connection: sqlite3.Connection) -> None:
        """Add latency, circuit-breaker and quality columns to media_sources."""
        columns = {
            str(row["name"])
            for row in connection.execute("PRAGMA table_info(media_sources)").fetchall()
        }
        for name, definition in (
            ("latency_ms", "INTEGER"),
            ("circuit_state", "TEXT NOT NULL DEFAULT 'CLOSED'"),
            ("fail_count", "INTEGER NOT NULL DEFAULT 0"),
            ("cooldown_until", "REAL"),
            ("quality", "TEXT NOT NULL DEFAULT '自动'"),
        ):
            if name not in columns:
                connection.execute(
                    f"ALTER TABLE media_sources ADD COLUMN {name} {definition}"
                )
        connection.commit()

    @staticmethod
    def _migrate_video_path_uniqueness(connection: sqlite3.Connection) -> None:
        has_path_only_unique = False
        for index in connection.execute("PRAGMA index_list(videos)").fetchall():
            if not int(index["unique"]):
                continue
            columns = [
                str(row["name"])
                for row in connection.execute(
                    f"PRAGMA index_info('{index['name']}')"
                ).fetchall()
            ]
            if columns == ["path"]:
                has_path_only_unique = True
                break
        if not has_path_only_unique:
            return

        connection.executescript(
            """
            CREATE TABLE videos_source_scoped (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                path TEXT NOT NULL,
                name TEXT NOT NULL,
                size INTEGER NOT NULL DEFAULT 0,
                modified TEXT,
                thumb TEXT,
                active INTEGER NOT NULL DEFAULT 1,
                hidden INTEGER NOT NULL DEFAULT 0,
                last_seen TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
                scan_id TEXT,
                fast_start TEXT,
                fast_start_checked_at TEXT,
                fast_start_detail TEXT,
                source TEXT NOT NULL DEFAULT 'guangya',
                author TEXT,
                duration_seconds REAL,
                media_format TEXT,
                media_kind TEXT NOT NULL DEFAULT 'video',
                metadata_checked_at TEXT,
                metadata_detail TEXT,
                UNIQUE(source, path)
            );
            INSERT INTO videos_source_scoped(
                id, path, name, size, modified, thumb, active, last_seen,
                hidden, fast_start, fast_start_checked_at, fast_start_detail, source,
                author, duration_seconds, media_format, media_kind,
                metadata_checked_at, metadata_detail
            )
            SELECT
                id, path, name, size, modified, thumb, active, last_seen,
                hidden, fast_start, fast_start_checked_at, fast_start_detail, source,
                author, duration_seconds, media_format, media_kind,
                metadata_checked_at, metadata_detail
            FROM videos;
            DROP TABLE videos;
            ALTER TABLE videos_source_scoped RENAME TO videos;
            """
        )

    def _connect(self) -> sqlite3.Connection:
        connection = sqlite3.connect(self.path, timeout=10, check_same_thread=False)
        connection.row_factory = sqlite3.Row
        connection.execute("PRAGMA foreign_keys = ON")
        return connection

    @staticmethod
    def _backfill_asmr_author_directories(connection: sqlite3.Connection) -> None:
        rows = connection.execute(
            """
            SELECT v.source, v.path, v.author
            FROM videos v
            JOIN media_sources s ON s.id = v.source AND s.section = 'asmr'
            WHERE v.author IS NOT NULL AND TRIM(v.author) != ''
            """
        ).fetchall()
        records: set[tuple[str, str, str]] = set()
        for row in rows:
            source = str(row["source"])
            author = str(row["author"])
            parent = posixpath.dirname(str(row["path"])) or "/"
            parts = parent.strip("/").split("/")
            matching = [index for index, part in enumerate(parts) if part == author]
            author_path = "/" + "/".join(parts[: matching[-1] + 1]) if matching else parent
            records.add((source, author_path, author))
        connection.executemany(
            "INSERT OR IGNORE INTO asmr_author_directories(source, path, author) VALUES(?, ?, ?)",
            sorted(records),
        )
        connection.commit()

    def replace_scan(self, videos: Iterable[dict[str, Any]], *, source: str = "guangya") -> int:
        """Atomically replace a source with a complete listing.

        Only valid when the caller already holds the *whole* listing in memory;
        streaming scans stage batches through :meth:`commit_scan_step` and call
        :meth:`finalize_scan` once every directory succeeded.
        """
        scan_marker = secrets.token_hex(16)
        return self._replace_scan_locked(
            videos, source=source, scan_marker=scan_marker, finalize=True
        )

    def _set_scan_id(
        self,
        connection: sqlite3.Connection,
        *,
        source: str,
        marker: str,
    ) -> None:
        connection.execute(
            "UPDATE videos SET scan_id = ? WHERE source = ? AND last_seen = ?",
            (marker, source, marker),
        )

    def finalize_scan(self, *, source: str, marker: str) -> int:
        """Retire media this source no longer reports after a complete scan."""
        with self._lock, self._connect() as connection:
            connection.execute("BEGIN IMMEDIATE")
            retired = self._finalize_locked(connection, source=source, marker=marker)
            connection.commit()
        return retired

    def _finalize_locked(
        self,
        connection: sqlite3.Connection,
        *,
        source: str,
        marker: str,
    ) -> int:
        self._set_scan_id(connection, source=source, marker=marker)
        cursor = connection.execute(
            """
            UPDATE videos
            SET active = 0
            WHERE source = ? AND active = 1 AND scan_id IS NOT ?
            """,
            (source, marker),
        )
        connection.execute(
            "DELETE FROM asmr_author_directories WHERE source = ? AND scan_id IS NOT ?",
            (source, marker),
        )
        return int(cursor.rowcount)

    def abort_scan(self, *, source: str, marker: str) -> None:
        with self._lock, self._connect() as connection:
            connection.execute("BEGIN IMMEDIATE")
            self._set_scan_id(connection, source=source, marker=marker)
            connection.execute(
                """
                UPDATE videos
                SET active = 0, scan_id = NULL
                WHERE source = ? AND active = 1 AND scan_id = ?
                """,
                (source, marker),
            )
            connection.commit()

    def create_scan_job(
        self,
        *,
        source: str,
        root_path: str,
        excluded_paths: str = "[]",
        base_url: str,
        scan_mode: str,
        section: str,
    ) -> dict[str, Any]:
        job_id = secrets.token_hex(12)
        marker = secrets.token_hex(16)
        with self._lock, self._connect() as connection:
            connection.execute("BEGIN IMMEDIATE")
            connection.execute(
                """
                UPDATE media_scan_jobs
                SET status = 'superseded', updated_at = CURRENT_TIMESTAMP
                WHERE source = ? AND status != 'superseded'
                """,
                (source,),
            )
            connection.execute(
                """
                DELETE FROM media_scan_directories
                WHERE job_id IN (
                    SELECT id FROM media_scan_jobs
                    WHERE source = ? AND status = 'superseded'
                )
                """,
                (source,),
            )
            connection.execute(
                """
                INSERT INTO media_scan_jobs(
                    id, source, marker, root_path, excluded_paths,
                    base_url, scan_mode, section, status
                )
                VALUES(?, ?, ?, ?, ?, ?, ?, ?, 'queued')
                """,
                (
                    job_id, source, marker, root_path, excluded_paths,
                    base_url, scan_mode, section,
                ),
            )
            connection.commit()
        return self.get_scan_job(job_id)

    def get_scan_job(self, job_id: str) -> dict[str, Any] | None:
        with self._lock, self._connect() as connection:
            row = connection.execute(
                "SELECT * FROM media_scan_jobs WHERE id = ?", (job_id,)
            ).fetchone()
        return dict(row) if row else None

    def latest_incomplete_scan_job(self, *, source: str) -> dict[str, Any] | None:
        with self._lock, self._connect() as connection:
            row = connection.execute(
                """
                SELECT * FROM media_scan_jobs
                WHERE source = ? AND status IN ('queued', 'running', 'interrupted')
                ORDER BY created_at DESC, id DESC LIMIT 1
                """,
                (source,),
            ).fetchone()
        return dict(row) if row else None

    def latest_scan_job(self, *, source: str) -> dict[str, Any] | None:
        with self._lock, self._connect() as connection:
            row = connection.execute(
                """
                SELECT * FROM media_scan_jobs
                WHERE source = ? AND status != 'superseded'
                ORDER BY created_at DESC, id DESC LIMIT 1
                """,
                (source,),
            ).fetchone()
        return dict(row) if row else None

    def reconcile_orphaned_scan_jobs(self) -> list[str]:
        """Reopen scans whose worker disappeared with the process.

        A scan only runs inside the application process, so a job still marked
        ``running`` at startup cannot have an owner any more. Leaving it that
        way made the management view show a scan that never advanced and could
        never finish. Marking it ``interrupted`` keeps the recorded progress and
        lets the next manual scan continue from the pending directories.
        """
        with self._lock, self._connect() as connection:
            connection.execute("BEGIN IMMEDIATE")
            rows = connection.execute(
                """
                SELECT id FROM media_scan_jobs
                WHERE status = 'running'
                ORDER BY created_at
                """
            ).fetchall()
            job_ids = [str(row["id"]) for row in rows]
            if not job_ids:
                return []
            placeholders = ",".join("?" for _ in job_ids)
            connection.execute(
                f"""
                UPDATE media_scan_jobs
                SET status = 'interrupted',
                    error = COALESCE(error, '扫描进程重启，重新扫描即可续扫'),
                    updated_at = CURRENT_TIMESTAMP
                WHERE id IN ({placeholders})
                """,
                job_ids,
            )
            connection.execute(
                f"""
                UPDATE media_scan_directories
                SET status = 'pending', updated_at = CURRENT_TIMESTAMP
                WHERE status = 'working' AND job_id IN ({placeholders})
                """,
                job_ids,
            )
            connection.commit()
        return job_ids

    def update_scan_job_status(
        self,
        job_id: str,
        status: str,
        *,
        error: str | None = None,
        count_attempt: bool = True,
    ) -> None:
        """Record the new status of a scan job."""
        with self._lock, self._connect() as connection:
            connection.execute(
                """
                UPDATE media_scan_jobs
                SET status = ?, error = ?,
                    attempts = attempts + ?,
                    updated_at = CURRENT_TIMESTAMP,
                    completed_at = CASE
                        WHEN ? = 'completed' THEN CURRENT_TIMESTAMP
                        ELSE completed_at
                    END
                WHERE id = ?
                """,
                (status, error, 1 if count_attempt else 0, status, job_id),
            )

    def resume_scan_job(
        self, job_id: str, *, max_attempts: int = SCAN_STEP_MAX_ATTEMPTS
    ) -> int:
        """Requeue claimed and previously failed steps for a manual rescan.

        Failed steps are left alone while a run is in progress, so one bad
        directory ends the run instead of being retried in a tight loop; the
        next manual scan of the source requeues them here. Steps that already
        burned through their attempt budget stay failed: the scan then finishes
        with a warning instead of retrying the same directory forever.
        """
        with self._lock, self._connect() as connection:
            cursor = connection.execute(
                """
                UPDATE media_scan_directories
                SET status = 'pending', updated_at = CURRENT_TIMESTAMP
                WHERE job_id = ?
                  AND (
                    status = 'working'
                    OR (status = 'failed' AND attempts < ?)
                  )
                """,
                (job_id, max(1, int(max_attempts))),
            )
        return int(cursor.rowcount)

    def exhausted_scan_step_paths(
        self, job_id: str, *, max_attempts: int = SCAN_STEP_MAX_ATTEMPTS
    ) -> list[str]:
        """Directories that failed often enough for us to stop retrying them."""
        with self._lock, self._connect() as connection:
            rows = connection.execute(
                """
                SELECT path FROM media_scan_directories
                WHERE job_id = ? AND status = 'failed' AND attempts >= ?
                ORDER BY path
                """,
                (job_id, max(1, int(max_attempts))),
            ).fetchall()
        return [str(row["path"]) for row in rows]

    def carry_over_scan_paths(
        self, *, source: str, marker: str, paths: Sequence[str]
    ) -> int:
        """Keep media under unreadable directories from being retired.

        A directory we could not list tells us nothing about its contents, so
        its already indexed media stays active instead of looking deleted.
        """
        prefixes = [str(path).rstrip("/") for path in paths if str(path).strip("/")]
        if not prefixes:
            return 0
        carried = 0
        with self._lock, self._connect() as connection:
            connection.execute("BEGIN IMMEDIATE")
            for prefix in prefixes:
                escaped = (
                    prefix.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
                )
                cursor = connection.execute(
                    """
                    UPDATE videos
                    SET scan_id = ?
                    WHERE source = ? AND active = 1
                      AND (path = ? OR path LIKE ? ESCAPE '\\')
                    """,
                    (marker, source, prefix, f"{escaped}/%"),
                )
                carried += int(cursor.rowcount)
                connection.execute(
                    """
                    UPDATE asmr_author_directories
                    SET scan_id = ?
                    WHERE source = ? AND (path = ? OR path LIKE ? ESCAPE '\\')
                    """,
                    (marker, source, prefix, f"{escaped}/%"),
                )
            connection.commit()
        return carried

    def seed_scan_directories(self, job_id: str, steps: Sequence[tuple[str, str]]) -> int:
        records = [(job_id, kind, path) for kind, path in steps if path]
        if not records:
            return 0
        with self._lock, self._connect() as connection:
            connection.executemany(
                """
                INSERT INTO media_scan_directories(job_id, kind, path, status)
                VALUES(?, ?, ?, 'pending')
                ON CONFLICT(job_id, kind, path) DO UPDATE SET
                    status = CASE
                        WHEN media_scan_directories.status = 'completed'
                            THEN media_scan_directories.status
                        ELSE 'pending'
                    END,
                    updated_at = CURRENT_TIMESTAMP
                """,
                records,
            )
        return len(records)

    def next_scan_step(self, job_id: str) -> dict[str, Any] | None:
        """Claim the next pending step, never a step that already failed."""
        with self._lock, self._connect() as connection:
            connection.execute("BEGIN IMMEDIATE")
            row = connection.execute(
                """
                SELECT * FROM media_scan_directories
                WHERE job_id = ? AND status = 'pending'
                ORDER BY path LIMIT 1
                """,
                (job_id,),
            ).fetchone()
            if not row:
                connection.commit()
                return None
            claimed = dict(row)
            connection.execute(
                """
                UPDATE media_scan_directories
                SET status = 'working', attempts = attempts + 1, updated_at = CURRENT_TIMESTAMP
                WHERE job_id = ? AND kind = ? AND path = ?
                """,
                (job_id, claimed["kind"], claimed["path"]),
            )
            connection.commit()
        return claimed

    def commit_scan_step(
        self,
        job_id: str,
        *,
        source: str,
        marker: str,
        kind: str,
        path: str,
        videos: Iterable[dict[str, Any]] = (),
        authors: Sequence[dict[str, str]] = (),
        steps: Sequence[tuple[str, str]] = (),
    ) -> int:
        """Persist one finished directory atomically.

        Writes the discovered media, enqueues child steps and marks the step
        complete in a single transaction, so a crash never loses progress and a
        resumed run never re-lists a directory that already committed cleanly.
        """
        count = 0

        def records():
            nonlocal count
            for video in videos:
                count += 1
                yield {
                    **video,
                    "name": str(video.get("name") or ""),
                    "size": int(video.get("size") or 0),
                    "modified": video.get("modified"),
                    "thumb": str(video.get("thumb") or ""),
                    "source": source,
                    "author": video.get("author"),
                    "duration_seconds": video.get("duration_seconds"),
                    "media_format": video.get("media_format"),
                    "media_kind": video.get("media_kind") or "video",
                    "scan_marker": marker,
                }

        with self._lock, self._connect() as connection:
            connection.execute("BEGIN IMMEDIATE")
            rows = list(records())
            if rows:
                connection.executemany(
                    """
                    INSERT INTO videos(
                        path, name, size, modified, thumb, source, author,
                        duration_seconds, media_format, media_kind, active, last_seen
                    )
                    VALUES(
                        :path, :name, :size, :modified, :thumb, :source, :author,
                        :duration_seconds, :media_format, :media_kind, 1, :scan_marker
                    )
                    ON CONFLICT(source, path) DO UPDATE SET
                        name = excluded.name,
                        size = excluded.size,
                        modified = excluded.modified,
                        thumb = excluded.thumb,
                        author = excluded.author,
                        duration_seconds = COALESCE(
                            videos.duration_seconds, excluded.duration_seconds
                        ),
                        media_format = excluded.media_format,
                        media_kind = CASE
                            WHEN LOWER(COALESCE(excluded.media_format, '')) = 'm3u8' THEN 'video'
                            WHEN videos.metadata_checked_at IS NOT NULL THEN videos.media_kind
                            ELSE excluded.media_kind
                        END,
                        active = CASE WHEN videos.hidden = 1 THEN 0 ELSE 1 END,
                        last_seen = excluded.last_seen
                    """,
                    rows,
                )
                self._set_scan_id(connection, source=source, marker=marker)
            if authors:
                connection.executemany(
                    """
                    INSERT INTO asmr_author_directories(source, path, author, scan_id)
                    VALUES(?, ?, ?, ?)
                    ON CONFLICT(source, path) DO UPDATE SET
                        author = excluded.author,
                        scan_id = excluded.scan_id
                    """,
                    [
                        (source, item["path"], item["author"], marker)
                        for item in authors
                    ],
                )
            connection.executemany(
                """
                INSERT INTO media_scan_directories(job_id, kind, path, status)
                VALUES(?, ?, ?, 'pending')
                ON CONFLICT(job_id, kind, path) DO NOTHING
                """,
                [(job_id, step_kind, step_path) for step_kind, step_path in steps if step_path],
            )
            connection.execute(
                """
                UPDATE media_scan_directories
                SET status = 'completed', items = ?, error = NULL, updated_at = CURRENT_TIMESTAMP
                WHERE job_id = ? AND kind = ? AND path = ?
                """,
                (count, job_id, kind, path),
            )
            connection.commit()
        return count

    def fail_scan_step(self, job_id: str, kind: str, path: str, error: str) -> None:
        with self._lock, self._connect() as connection:
            connection.execute(
                """
                UPDATE media_scan_directories
                SET status = 'failed', error = ?, updated_at = CURRENT_TIMESTAMP
                WHERE job_id = ? AND kind = ? AND path = ?
                """,
                (error, job_id, kind, path),
            )

    def scan_step_progress(
        self,
        *,
        job_id: str,
        source: str,
        marker: str,
        max_attempts: int = SCAN_STEP_MAX_ATTEMPTS,
    ) -> dict[str, int]:
        with self._lock, self._connect() as connection:
            row = connection.execute(
                """
                SELECT
                    (SELECT COUNT(*) FROM media_scan_directories WHERE job_id = ?) AS total,
                    (SELECT COUNT(*) FROM media_scan_directories WHERE job_id = ? AND status = 'completed') AS completed,
                    (SELECT COUNT(*) FROM media_scan_directories WHERE job_id = ? AND status = 'pending') AS pending,
                    (SELECT COUNT(*) FROM media_scan_directories WHERE job_id = ? AND status = 'failed') AS failed,
                    (SELECT COUNT(*) FROM media_scan_directories WHERE job_id = ? AND status = 'failed' AND attempts < ?) AS retryable,
                    (SELECT COUNT(*) FROM media_scan_directories WHERE job_id = ? AND status = 'failed' AND attempts >= ?) AS exhausted,
                    (SELECT COUNT(*) FROM videos WHERE source = ? AND last_seen = ?) AS files
                """,
                (
                    job_id,
                    job_id,
                    job_id,
                    job_id,
                    job_id,
                    max(1, int(max_attempts)),
                    job_id,
                    max(1, int(max_attempts)),
                    source,
                    marker,
                ),
            ).fetchone()
        return {
            "directories_total": int(row["total"]),
            "directories_completed": int(row["completed"]),
            "directories_pending": int(row["pending"]),
            "directories_failed": int(row["failed"]),
            "directories_retryable": int(row["retryable"]),
            "directories_exhausted": int(row["exhausted"]),
            "files_discovered": int(row["files"]),
        }

    def pending_scan_step_count(self, job_id: str) -> int:
        with self._lock, self._connect() as connection:
            row = connection.execute(
                """
                SELECT COUNT(*) FROM media_scan_directories
                WHERE job_id = ? AND status IN ('pending', 'working', 'failed')
                """,
                (job_id,),
            ).fetchone()
        return int(row[0])

    def active_media_count(self, *, source: str) -> int:
        with self._lock, self._connect() as connection:
            row = connection.execute(
                "SELECT COUNT(*) FROM videos WHERE source = ? AND active = 1",
                (source,),
            ).fetchone()
        return int(row[0])

    def source_scan_states(self) -> dict[str, dict[str, Any]]:
        with self._lock, self._connect() as connection:
            rows = connection.execute(
                """
                SELECT * FROM media_scan_jobs
                WHERE status != 'superseded'
                ORDER BY created_at DESC, id DESC
                """
            ).fetchall()
        states: dict[str, dict[str, Any]] = {}
        for row in rows:
            source = str(row["source"])
            if source in states:
                continue
            states[source] = dict(row)
        return states


    def _replace_scan_locked(
        self,
        videos: Iterable[dict[str, Any]],
        *,
        source: str,
        scan_marker: str,
        commit: bool = True,
        finalize: bool = False,
    ) -> int:
        """Insert or refresh every record for one scan pass.

        ``last_seen`` holds ``scan_marker`` for every row touched by this pass, so
        callers can stage rows in batches. Batches never retire rows: only an
        explicit :meth:`finalize_scan` (or ``finalize=True`` here) may do that.
        """

        count = 0

        def records():
            nonlocal count
            for video in videos:
                count += 1
                yield {
                    **video,
                    "name": str(video.get("name") or ""),
                    "size": int(video.get("size") or 0),
                    "modified": video.get("modified"),
                    "thumb": str(video.get("thumb") or ""),
                    "source": source,
                    "author": video.get("author"),
                    "duration_seconds": video.get("duration_seconds"),
                    "media_format": video.get("media_format"),
                    "media_kind": video.get("media_kind") or "video",
                    "scan_marker": scan_marker,
                }

        with self._lock, self._connect() as connection:
            connection.execute("BEGIN IMMEDIATE")
            rows = list(records())
            connection.executemany(
                """
                INSERT INTO videos(
                    path, name, size, modified, thumb, source, author,
                    duration_seconds, media_format, media_kind, active, last_seen
                )
                VALUES(
                    :path, :name, :size, :modified, :thumb, :source, :author,
                    :duration_seconds, :media_format, :media_kind, 1, :scan_marker
                )
                ON CONFLICT(source, path) DO UPDATE SET
                    name = excluded.name,
                    size = excluded.size,
                    modified = excluded.modified,
                    thumb = excluded.thumb,
                    author = excluded.author,
                    duration_seconds = COALESCE(videos.duration_seconds, excluded.duration_seconds),
                    media_format = excluded.media_format,
                    media_kind = CASE
                        WHEN LOWER(COALESCE(excluded.media_format, '')) = 'm3u8' THEN 'video'
                        WHEN videos.metadata_checked_at IS NOT NULL THEN videos.media_kind
                        ELSE excluded.media_kind
                    END,
                    active = CASE WHEN videos.hidden = 1 THEN 0 ELSE 1 END,
                    last_seen = excluded.last_seen
                """,
                rows,
            )
            is_asmr = source in {"asmr", "asmr6"} or connection.execute(
                "SELECT 1 FROM media_sources WHERE id = ? AND section = 'asmr'",
                (source,),
            ).fetchone()
            if is_asmr:
                authors: set[tuple[str, str, str, str]] = set()
                for row in rows:
                    author = str(row.get("author") or "").strip()
                    if not author:
                        continue
                    parent = posixpath.dirname(str(row["path"])) or "/"
                    parts = parent.strip("/").split("/")
                    matching = [index for index, part in enumerate(parts) if part == author]
                    author_path = "/" + "/".join(parts[: matching[-1] + 1]) if matching else parent
                    authors.add((source, author_path, author, scan_marker))
                connection.executemany(
                    """
                    INSERT INTO asmr_author_directories(source, path, author, scan_id)
                    VALUES(?, ?, ?, ?)
                    ON CONFLICT(source, path) DO UPDATE SET
                        author = excluded.author,
                        scan_id = excluded.scan_id
                    """,
                    sorted(authors),
                )
            if finalize:
                self._finalize_locked(connection, source=source, marker=scan_marker)
            else:
                self._set_scan_id(connection, source=source, marker=scan_marker)
            if commit:
                connection.commit()
        return count

    def hide_videos(self, video_ids: Sequence[int]) -> int:
        ids = sorted({int(video_id) for video_id in video_ids})
        if not ids:
            return 0
        placeholders = ",".join("?" for _ in ids)
        with self._lock, self._connect() as connection:
            cursor = connection.execute(
                f"""
                UPDATE videos
                SET active = 0, hidden = 1
                WHERE id IN ({placeholders})
                """,
                ids,
            )
            connection.execute(
                f"DELETE FROM movies WHERE video_id IN ({placeholders})",
                ids,
            )
            connection.commit()
        return cursor.rowcount

    def get_video(self, video_id: int) -> dict[str, Any] | None:
        with self._lock, self._connect() as connection:
            row = connection.execute(
                "SELECT * FROM videos WHERE id = ? AND active = 1", (video_id,)
            ).fetchone()
        return dict(row) if row else None

    def sync_movie_index(self, source: str, parser: Any) -> int:
        with self._lock, self._connect() as connection:
            rows = connection.execute(
                """
                SELECT id, source, name, thumb
                FROM videos
                WHERE source = ? AND active = 1
                ORDER BY id
                """,
                (source,),
            ).fetchall()
            parsed_rows = []
            for row in rows:
                parsed = parser(str(row["name"]))
                # TVBox and HTTP-backed scans carry playable cover URLs in
                # ``videos.thumb``. Keep relative thumbnails out of ``movies``;
                # their public API still falls back to the video poster route.
                thumb = str(row["thumb"] or "").strip()
                http_thumb = (
                    thumb
                    if thumb.lower().startswith(("http://", "https://"))
                    else ""
                )
                parsed_rows.append(
                    {
                        "video_id": int(row["id"]),
                        "source": source,
                        "display_title": parsed.display_title,
                        "normalized_title": parsed.normalized_title,
                        "year": parsed.year,
                        "code": parsed.code,
                        "poster_url": http_thumb,
                    }
                )
            connection.executemany(
                """
                INSERT INTO movies(
                    video_id, source, display_title, normalized_title, year, code,
                    poster_url, backdrop_url
                )
                VALUES(
                    :video_id, :source, :display_title, :normalized_title, :year, :code,
                    :poster_url, :poster_url
                )
                ON CONFLICT(video_id) DO UPDATE SET
                    source = excluded.source,
                    display_title = CASE
                        WHEN movies.match_status IN ('matched', 'manual') THEN movies.display_title
                        ELSE excluded.display_title
                    END,
                    normalized_title = CASE
                        WHEN movies.match_status IN ('matched', 'manual') THEN movies.normalized_title
                        ELSE excluded.normalized_title
                    END,
                    year = CASE
                        WHEN movies.match_status IN ('matched', 'manual') THEN movies.year
                        ELSE excluded.year
                    END,
                    code = COALESCE(excluded.code, movies.code),
                    poster_url = CASE
                        WHEN TRIM(COALESCE(movies.poster_url, '')) <> '' THEN movies.poster_url
                        ELSE excluded.poster_url
                    END,
                    backdrop_url = CASE
                        WHEN TRIM(COALESCE(movies.backdrop_url, '')) <> '' THEN movies.backdrop_url
                        ELSE excluded.backdrop_url
                    END,
                    updated_at = CURRENT_TIMESTAMP
                """,
                parsed_rows,
            )
            connection.execute(
                """
                DELETE FROM movies
                WHERE source = ?
                  AND video_id NOT IN (
                      SELECT id FROM videos WHERE source = ? AND active = 1
                  )
                """,
                (source, source),
            )
            connection.commit()
        return len(rows)

    def sync_tvbox_movie_index(
        self,
        source: str,
        items: list[dict[str, Any]],
        root: str,
    ) -> int:
        """Index TVBox feed items as virtual movie rows."""
        records = []
        for item in items:
            remote_id = str(item.get("vod_id") or item.get("id") or "").strip()
            name = str(item.get("vod_name") or item.get("name") or "").strip()
            if not remote_id or not name:
                continue
            pic = str(item.get("vod_pic") or item.get("pic") or "").strip()
            year_text = str(item.get("vod_year") or item.get("year") or "").strip()
            year_match = re.search(r"(19|20)\d{2}", year_text)
            records.append(
                {
                    "source": source,
                    "remote_id": remote_id,
                    "root": root,
                    "name": name,
                    "pic": pic,
                    "year": int(year_match.group(0)) if year_match else None,
                }
            )
        with self._lock, self._connect() as connection:
            connection.executemany(
                """
                UPDATE videos
                SET display_title = :name,
                    original_title = NULL,
                    year = :year,
                    poster_url = :pic,
                    backdrop_url = :pic
                WHERE source = :source AND path = :root || '/' || :remote_id
                """,
                records,
            )
        return len(records)

    def sync_drama_index(
        self,
        source: str,
        root_paths: Sequence[str] | str,
        builder: Any,
    ) -> int:
        """Rebuild the series index for one short-drama source.

        The resumable scan has already put every episode into ``videos``; this
        only groups them into series, keeps each episode's ``series_id``
        pointer in sync, and drops series whose folder no longer holds an
        active episode. Artwork and synopses survive a rescan: re-indexing a
        folder is not a reason to re-fetch what the site already gave us. A
        source may summarise several roots; the builder is handed all of them
        and reports which one each series came from.
        """
        with self._lock, self._connect() as connection:
            rows = connection.execute(
                """
                SELECT id, source, path, name
                FROM videos
                WHERE source = ? AND active = 1
                ORDER BY id
                """,
                (source,),
            ).fetchall()
            series = builder(root_paths, [dict(row) for row in rows])
            # Drop every pointer first so episodes of a series that disappeared
            # cannot keep an orphan ``series_id`` alive.
            connection.execute(
                "UPDATE videos SET series_id = NULL WHERE source = ? AND series_id IS NOT NULL",
                (source,),
            )
            connection.executemany(
                """
                INSERT INTO dramas(
                    id, source, root_path, folder, title, folder_title, category,
                    code, episode_count
                )
                VALUES(
                    :id, :source, :root_path, :folder, :title, :folder_title,
                    :category, :code, :episode_count
                )
                ON CONFLICT(id) DO UPDATE SET
                    root_path = excluded.root_path,
                    folder = excluded.folder,
                    folder_title = excluded.folder_title,
                    category = excluded.category,
                    code = COALESCE(excluded.code, dramas.code),
                    -- Some downloader folders are named after the play button
                    -- ("▶ 立即观看"); a metadata pass replaces those titles with
                    -- the real one, and a rescan must not undo that.
                    title = CASE
                        WHEN dramas.metadata_status = 'matched' THEN dramas.title
                        ELSE excluded.title
                    END,
                    episode_count = excluded.episode_count,
                    updated_at = CURRENT_TIMESTAMP
                """,
                [
                    {
                        "id": str(entry["id"]),
                        "source": str(entry["source"]),
                        "root_path": str(entry["root_path"]),
                        "folder": str(entry["folder"]),
                        "title": str(entry["folder_title"]),
                        "folder_title": str(entry["folder_title"]),
                        "category": entry.get("category"),
                        "code": entry.get("code"),
                        "episode_count": int(entry["episode_count"]),
                    }
                    for entry in series
                ],
            )
            episodes = [
                {"series_id": str(entry["id"]), "video_id": int(episode["video_id"])}
                for entry in series
                for episode in entry["episodes"]
            ]
            if episodes:
                connection.executemany(
                    "UPDATE videos SET series_id = :series_id WHERE id = :video_id",
                    episodes,
                )
            drama_ids = [str(entry["id"]) for entry in series]
            if drama_ids:
                placeholders = ",".join("?" for _ in drama_ids)
                connection.execute(
                    f"DELETE FROM dramas WHERE source = ? AND id NOT IN ({placeholders})",
                    [source, *drama_ids],
                )
            else:
                connection.execute("DELETE FROM dramas WHERE source = ?", (source,))
            connection.commit()
        return len(series)

    def sync_remote_drama_index(
        self,
        source: str,
        category: str,
        items: Sequence[dict[str, Any]],
    ) -> int:
        """Index a paginated remote drama category without filesystem semantics.

        Remote sources already provide a stable series id and metadata.  The
        episode rows remain ordinary ``videos`` so playback, favorites and
        progress keep using the existing contracts; only their ``series_id``
        and the corresponding drama rows are rebuilt here.
        """
        prefix = f"/html/{str(category).strip('/')}/"
        with self._lock, self._connect() as connection:
            rows = connection.execute(
                """
                SELECT id, path, active FROM videos
                WHERE source = ? AND path LIKE ?
                ORDER BY id
                """,
                (source, prefix + "%"),
            ).fetchall()
            by_remote: dict[str, list[sqlite3.Row]] = {}
            for row in rows:
                parts = str(row["path"]).strip("/").split("/")
                if len(parts) != 4 or parts[0] != "html" or parts[1] != category:
                    continue
                by_remote.setdefault(parts[2], []).append(row)

            connection.execute(
                "UPDATE videos SET series_id = NULL WHERE source = ? AND path LIKE ?",
                (source, prefix + "%"),
            )
            records: list[dict[str, Any]] = []
            episode_links: list[tuple[str, int]] = []
            for raw in items:
                remote_id = str(raw.get("remote_id") or "").strip()
                if not remote_id:
                    continue
                active_rows = [row for row in by_remote.get(remote_id, []) if int(row["active"] or 0)]
                if not active_rows:
                    continue
                drama_id = f"html:{source}:{category}:{remote_id}"
                title = str(raw.get("name") or remote_id).strip()
                folder = f"{category}/{remote_id}"
                tags = raw.get("tags") or []
                if not isinstance(tags, list):
                    tags = [tags]
                tags_json = json.dumps(
                    [str(tag).strip() for tag in tags if str(tag).strip()],
                    ensure_ascii=False,
                )
                records.append(
                    {
                        "id": drama_id,
                        "source": source,
                        "root_path": prefix.rstrip("/"),
                        "folder": folder,
                        "title": title,
                        "folder_title": title,
                        "category": category,
                        "code": remote_id,
                        "poster_url": str(raw.get("poster_url") or "").strip() or None,
                        "overview": str(raw.get("overview") or "").strip() or None,
                        "tags": tags_json,
                        "episode_count": len(active_rows),
                        "metadata_status": "matched"
                        if str(raw.get("overview") or "").strip() or tags
                        else "pending",
                    }
                )
                episode_links.extend((drama_id, int(row["id"])) for row in active_rows)

            connection.executemany(
                """
                INSERT INTO dramas(
                    id, source, root_path, folder, title, folder_title, category,
                    code, poster_url, overview, tags, episode_count,
                    metadata_status, scraped_at
                )
                VALUES(
                    :id, :source, :root_path, :folder, :title, :folder_title,
                    :category, :code, :poster_url, :overview, :tags,
                    :episode_count, :metadata_status,
                    CASE WHEN :metadata_status = 'matched' THEN CURRENT_TIMESTAMP ELSE NULL END
                )
                ON CONFLICT(id) DO UPDATE SET
                    root_path = excluded.root_path,
                    folder = excluded.folder,
                    folder_title = excluded.folder_title,
                    category = excluded.category,
                    code = excluded.code,
                    title = excluded.title,
                    poster_url = COALESCE(excluded.poster_url, dramas.poster_url),
                    overview = COALESCE(excluded.overview, dramas.overview),
                    tags = CASE
                        WHEN excluded.tags = '[]' THEN dramas.tags
                        ELSE excluded.tags
                    END,
                    episode_count = excluded.episode_count,
                    metadata_status = CASE
                        WHEN excluded.metadata_status = 'matched' THEN 'matched'
                        ELSE dramas.metadata_status
                    END,
                    scraped_at = CASE
                        WHEN excluded.metadata_status = 'matched' THEN CURRENT_TIMESTAMP
                        ELSE dramas.scraped_at
                    END,
                    updated_at = CURRENT_TIMESTAMP
                """,
                records,
            )
            if episode_links:
                connection.executemany(
                    "UPDATE videos SET series_id = ? WHERE id = ?",
                    episode_links,
                )
            drama_ids = [record["id"] for record in records]
            if drama_ids:
                placeholders = ",".join("?" for _ in drama_ids)
                connection.execute(
                    f"DELETE FROM dramas WHERE source = ? AND category = ? AND id NOT IN ({placeholders})",
                    [source, category, *drama_ids],
                )
            else:
                connection.execute(
                    "DELETE FROM dramas WHERE source = ? AND category = ?",
                    (source, category),
                )
            connection.commit()
        return len(records)

    def dramas(
        self,
        *,
        search: str = "",
        limit: int = 6,
        offset: int = 0,
        sources: Sequence[str] = (),
        category: str = "",
        sort: str = "cover",
    ) -> list[dict[str, Any]]:
        conditions, params = self._drama_conditions(
            search=search,
            sources=sources,
            category=category,
        )
        cover_rank = "CASE WHEN LOWER(COALESCE(d.poster_url, '')) <> '' THEN 0 ELSE 1 END"
        order_by = {
            "newest": (
                "COALESCE((SELECT MAX(v.modified) FROM videos v "
                "WHERE v.series_id = d.id AND v.active = 1), '') DESC, "
                "d.title COLLATE NOCASE, d.id"
            ),
            "oldest": (
                "COALESCE((SELECT MIN(v.modified) FROM videos v "
                "WHERE v.series_id = d.id AND v.active = 1), '') ASC, "
                "d.title COLLATE NOCASE, d.id"
            ),
            "name": "d.title COLLATE NOCASE, d.id",
        }.get(sort, f"{cover_rank}, d.title COLLATE NOCASE, d.id")
        params.extend([max(1, limit), max(0, offset)])
        with self._lock, self._connect() as connection:
            rows = connection.execute(
                f"""
                SELECT d.*
                FROM dramas d
                WHERE {' AND '.join(conditions)}
                ORDER BY {order_by}
                LIMIT ? OFFSET ?
                """,
                params,
            ).fetchall()
        return [dict(row) for row in rows]

    def drama_count(
        self,
        *,
        search: str = "",
        sources: Sequence[str] = (),
        category: str = "",
    ) -> int:
        conditions, params = self._drama_conditions(
            search=search,
            sources=sources,
            category=category,
        )
        with self._lock, self._connect() as connection:
            row = connection.execute(
                f"""
                SELECT COUNT(*) FROM dramas d
                WHERE {' AND '.join(conditions)}
                """,
                params,
            ).fetchone()
        return int(row[0] or 0)

    def drama_category_counts(
        self,
        *,
        search: str = "",
        sources: Sequence[str] = (),
    ) -> dict[str, int]:
        """Count the indexed series of every category in one query.

        The wall is grouped by the downloader's first-level folder, so it needs
        a per-category total before it can decide which sections to render.
        Ordering here (biggest library first, then by name) is what the wall
        shows, so the client never has to sort sections itself.
        """
        conditions, params = self._drama_conditions(search=search, sources=sources)
        with self._lock, self._connect() as connection:
            rows = connection.execute(
                f"""
                SELECT {DRAMA_CATEGORY_EXPR} AS category, COUNT(*) AS total
                FROM dramas d
                WHERE {' AND '.join(conditions)}
                GROUP BY category
                ORDER BY total DESC, category COLLATE NOCASE
                """,
                params,
            ).fetchall()
        return {str(row[0]): int(row[1] or 0) for row in rows}

    def _drama_conditions(
        self,
        *,
        search: str,
        sources: Sequence[str],
        category: str = "",
    ) -> tuple[list[str], list[Any]]:
        """Shared WHERE for every drama listing, so paging cannot drift.

        A folder with no active episode is not a browsable series: it would show
        up as an empty poster and only make the wall look broken.
        """
        source_clause, source_params = self._sources_clause(sources)
        source_clause = source_clause.replace("source IN", "d.source IN")
        conditions = ["d.episode_count > 0", source_clause]
        params: list[Any] = list(source_params)
        if category:
            conditions.append(f"{DRAMA_CATEGORY_EXPR} = ?")
            params.append(category)
        if search:
            escaped = self._escape_like(search)
            conditions.append(
                "(d.title LIKE ? ESCAPE '\\' OR d.folder_title LIKE ? ESCAPE '\\'"
                " OR d.code LIKE ? ESCAPE '\\')"
            )
            params.extend([f"%{escaped}%"] * 3)
        return conditions, params

    def get_drama(self, drama_id: str, *, sources: Sequence[str] = ()) -> dict[str, Any] | None:
        source_clause, source_params = self._sources_clause(sources)
        source_clause = source_clause.replace("source IN", "d.source IN")
        with self._lock, self._connect() as connection:
            row = connection.execute(
                f"""
                SELECT d.* FROM dramas d
                WHERE d.id = ? AND {source_clause}
                """,
                [drama_id, *source_params],
            ).fetchone()
        return dict(row) if row else None

    def drama_episodes(self, drama_id: str) -> list[dict[str, Any]]:
        with self._lock, self._connect() as connection:
            rows = connection.execute(
                """
                SELECT id AS video_id, name, path, size, modified, duration_seconds,
                       thumb, media_format, media_kind
                FROM videos
                WHERE series_id = ? AND active = 1
                """,
                (drama_id,),
            ).fetchall()
        return [dict(row) for row in rows]

    def drama_metadata_candidates(
        self,
        *,
        sources: Sequence[str] = (),
        force: bool = False,
    ) -> list[dict[str, Any]]:
        source_clause, source_params = self._sources_clause(sources)
        source_clause = source_clause.replace("source IN", "d.source IN")
        status_clause = (
            ""
            if force
            else "AND d.metadata_status IN ('pending', 'unmatched')"
        )
        with self._lock, self._connect() as connection:
            rows = connection.execute(
                f"""
                SELECT d.* FROM dramas d
                WHERE d.episode_count > 0 AND {source_clause} {status_clause}
                ORDER BY CASE d.metadata_status WHEN 'pending' THEN 0 ELSE 1 END, d.id
                """,
                source_params,
            ).fetchall()
        return [dict(row) for row in rows]

    def drama_metadata_summary(
        self,
        *,
        sources: Sequence[str] = (),
    ) -> dict[str, int | None]:
        if not sources:
            return {"total": 0, "pending": 0, "matched": 0, "unmatched": 0, "lastSuccess": None}
        source_clause, source_params = self._sources_clause(sources)
        source_clause = source_clause.replace("source IN", "d.source IN")
        with self._lock, self._connect() as connection:
            row = connection.execute(
                f"""
                SELECT
                    COUNT(*) AS total,
                    SUM(CASE WHEN d.metadata_status = 'pending' THEN 1 ELSE 0 END) AS pending,
                    SUM(CASE WHEN d.metadata_status = 'matched' THEN 1 ELSE 0 END) AS matched,
                    SUM(CASE WHEN d.metadata_status = 'unmatched' THEN 1 ELSE 0 END) AS unmatched,
                    MAX(CAST(strftime('%s', d.scraped_at) AS INTEGER)) AS last_success
                FROM dramas d
                WHERE d.episode_count > 0 AND {source_clause}
                """,
                source_params,
            ).fetchone()
        summary: dict[str, int | None] = {
            key: int(row[key] or 0)
            for key in ("total", "pending", "matched", "unmatched")
        }
        summary["lastSuccess"] = int(row["last_success"]) if row["last_success"] else None
        return summary

    def update_drama_metadata(self, drama_id: str, **values: Any) -> None:
        allowed = {"title", "overview", "tags", "poster_url", "code", "category", "metadata_status"}
        updates = {key: value for key, value in values.items() if key in allowed}
        if not updates:
            return
        updates["scraped_at"] = "CURRENT_TIMESTAMP"
        assignments = ", ".join(
            f"{key} = {value}" if value == "CURRENT_TIMESTAMP" else f"{key} = ?"
            for key, value in updates.items()
        )
        params = [value for value in updates.values() if value != "CURRENT_TIMESTAMP"]
        params.append(drama_id)
        with self._lock, self._connect() as connection:
            connection.execute(
                f"UPDATE dramas SET {assignments}, updated_at = CURRENT_TIMESTAMP WHERE id = ?",
                params,
            )
            connection.commit()

    def stats_by_source(self) -> dict[str, dict[str, int]]:
        """Return active file counts and byte totals in one aggregate query.

        The management screen needs the same totals scoped to several sections.
        Five separate scans of ``videos`` turn into lock contention when large
        TVBox libraries are indexed, so this gives the caller the raw values to
        aggregate in memory.
        """
        with self._lock, self._connect() as connection:
            rows = connection.execute(
                """
                SELECT source,
                       COUNT(*) AS active,
                       COALESCE(SUM(size), 0) AS bytes
                FROM videos
                WHERE active = 1
                GROUP BY source
                """
            ).fetchall()
        return {
            str(row["source"]): {
                "videos": int(row["active"]),
                "bytes": int(row["bytes"]),
            }
            for row in rows
        }

    def movie_metadata_summaries(
        self,
        *,
        sources: Sequence[str],
    ) -> dict[str, dict[str, int | None]]:
        """Summarise movie metadata status for every requested source.

        The query deliberately does not join ``videos`` to re-check
        ``active = 1``. ``movies`` rows are created per video and pruned by
        :meth:`sync_movie_index` at the end of every completed scan, so a row
        only survives while its video is active. Joining the 1.08M-row
        ``videos`` table for the same answer cost ~13s per management refresh
        on the live catalogue; reading ``movies`` alone answers it in ~1.3s
        with byte-identical results.
        """
        summary = {
            str(source): {
                "total": 0,
                "pending": 0,
                "matched": 0,
                "ambiguous": 0,
                "unmatched": 0,
                "lastSuccess": None,
            }
            for source in sources
        }
        if not sources:
            return summary
        source_clause, source_params = self._sources_clause(sources)
        source_clause = source_clause.replace("source IN", "m.source IN")
        with self._lock, self._connect() as connection:
            rows = connection.execute(
                f"""
                SELECT m.source,
                       COUNT(*) AS total,
                       SUM(CASE WHEN m.match_status = 'pending' THEN 1 ELSE 0 END) AS pending,
                       SUM(CASE WHEN m.match_status IN ('matched', 'manual') THEN 1 ELSE 0 END) AS matched,
                       SUM(CASE WHEN m.match_status = 'ambiguous' THEN 1 ELSE 0 END) AS ambiguous,
                       SUM(CASE WHEN m.match_status = 'unmatched' THEN 1 ELSE 0 END) AS unmatched,
                       MAX(CAST(strftime('%s', m.scraped_at) AS INTEGER)) AS last_success
                FROM movies m
                WHERE {source_clause}
                GROUP BY m.source
                """,
                source_params,
            ).fetchall()
        for row in rows:
            source = str(row["source"])
            summary[source] = {
                key: int(row[key] or 0)
                for key in ("total", "pending", "matched", "ambiguous", "unmatched")
            }
            summary[source]["lastSuccess"] = (
                int(row["last_success"]) if row["last_success"] else None
            )
        return summary

    def drama_metadata_summaries(
        self,
        *,
        sources: Sequence[str],
    ) -> dict[str, dict[str, int | None]]:
        """Summarise drama metadata status for every requested source."""
        summary = {
            str(source): {
                "total": 0,
                "pending": 0,
                "matched": 0,
                "unmatched": 0,
                "lastSuccess": None,
            }
            for source in sources
        }
        if not sources:
            return summary
        source_clause, source_params = self._sources_clause(sources)
        source_clause = source_clause.replace("source IN", "d.source IN")
        with self._lock, self._connect() as connection:
            rows = connection.execute(
                f"""
                SELECT d.source,
                       COUNT(*) AS total,
                       SUM(CASE WHEN d.metadata_status = 'pending' THEN 1 ELSE 0 END) AS pending,
                       SUM(CASE WHEN d.metadata_status = 'matched' THEN 1 ELSE 0 END) AS matched,
                       SUM(CASE WHEN d.metadata_status = 'unmatched' THEN 1 ELSE 0 END) AS unmatched,
                       MAX(CAST(strftime('%s', d.scraped_at) AS INTEGER)) AS last_success
                FROM dramas d
                WHERE d.episode_count > 0 AND {source_clause}
                GROUP BY d.source
                """,
                source_params,
            ).fetchall()
        for row in rows:
            source = str(row["source"])
            summary[source] = {
                key: int(row[key] or 0)
                for key in ("total", "pending", "matched", "unmatched")
            }
            summary[source]["lastSuccess"] = (
                int(row["last_success"]) if row["last_success"] else None
            )
        return summary

    def movies(
        self,
        *,
        search: str = "",
        limit: int = 24,
        offset: int = 0,
        sources: Sequence[str] = (),
        sort: str = "cover",
        direction: str = "",
        metadata_entity_id: int | None = None,
    ) -> list[dict[str, Any]]:
        """One page of the movie wall.

        The "cover" and "title" orders have to be readable from ``movies``
        alone, because that is what lets SQLite walk
        ``idx_movies_cover_order`` / ``idx_movies_title_order`` and stop after
        one page. The ranking used to consult ``videos.thumb`` and the failure
        ledger, which made the ORDER BY unindexable: the planner then drove
        from the 1.08M-row ``videos`` table and materialised a temp B-tree over
        all 858k movies, turning a single wall page into a thirty second query.

        Those two sorts therefore leave ``videos.active`` out of the driving
        query. That is safe rather than convenient: :meth:`sync_movie_index`
        prunes a source's ``movies`` rows at the end of every scan, so a row
        only survives while its video is active, and the live catalogue holds
        zero inactive ``movies`` rows. The time sort keeps the join in the
        driving position because it orders by ``v.modified``, and that plan is
        already index-backed.
        """
        source_clause, source_params = self._sources_clause(sources)
        source_clause = source_clause.replace("source IN", "m.source IN")
        conditions = [source_clause]
        params: list[Any] = list(source_params)
        if search:
            escaped = self._escape_like(search)
            conditions.append(
                "(m.display_title LIKE ? ESCAPE '\\' OR m.original_title LIKE ? ESCAPE '\\' "
                "OR EXISTS (SELECT 1 FROM movie_metadata_links search_link "
                "JOIN movie_metadata_entities search_entity ON search_entity.id = search_link.entity_id "
                "WHERE search_link.movie_id = m.id AND search_entity.name LIKE ? ESCAPE '\\'))"
            )
            params.extend([f"%{escaped}%", f"%{escaped}%", f"%{escaped}%"])
        if metadata_entity_id is not None:
            conditions.append(
                "EXISTS (SELECT 1 FROM movie_metadata_links mml "
                "WHERE mml.movie_id = m.id AND mml.entity_id = ?)"
            )
            params.append(int(metadata_entity_id))
        # "Has a cover" means the client will be handed an image, and the whole
        # verdict has to live on this one row. The shared catalogue and the
        # TVBox scan both write ``poster_url``, and the image proxy stamps
        # ``cover_failed_until`` when a host answers 404 or 502 - a declared
        # cover nobody serves paints the same empty placeholder as no cover at
        # all, so the two rank together and a wall page never leads with tiles
        # whose pictures never arrive.
        declared_cover = (
            "(LOWER(COALESCE(m.poster_url, '')) <> '' "
            "OR LOWER(COALESCE(m.backdrop_url, '')) <> '')"
        )
        cover_rank = (
            f"CASE WHEN {declared_cover} AND m.cover_failed_until IS NULL "
            "THEN 0 ELSE 1 END"
        )
        descending = str(direction).lower() == "desc"
        ascending = str(direction).lower() == "asc"
        if sort == "title":
            # Tapping the same option again flips the arrow, so both directions
            # have to be expressible here; the secondary keys follow along so
            # the order is still total and stable.
            order = (
                "m.display_title COLLATE NOCASE DESC, m.year DESC, m.id DESC"
                if descending
                else "m.display_title COLLATE NOCASE, m.year, m.id"
            )
        elif sort == "time":
            conditions.insert(0, "v.active = 1")
            # Newest first by default: a library page is browsed by what arrived
            # last, and v.modified is the downloader's own timestamp for the
            # file. "asc" asks for oldest first.
            order = (
                "v.modified ASC, m.id ASC"
                if ascending
                else "v.modified DESC, m.id DESC"
            )
        else:
            # "Cover first" has no meaningful reverse: the whole point of the
            # order is that artwork leads, so the direction is ignored here.
            order = f"{cover_rank}, m.display_title COLLATE NOCASE, m.year, m.id"
        page_limit = max(1, limit)
        page_offset = max(0, offset)
        with self._lock, self._connect() as connection:
            # A single selected source is the only case where the source-first
            # order is globally correct. A multi-source wall must keep the
            # existing global title/cover order, otherwise all rows from the
            # first source would appear before the next source.
            source_scoped = len(source_params) == 1
            if source_scoped and sort in {"cover", "title"}:
                index_name = (
                    "idx_movies_src_title_order"
                    if sort == "title"
                    else "idx_movies_src_cover_order"
                )
                page_order = order
                page_columns = "m.id, m.video_id, m.display_title, m.year"
                if sort == "cover":
                    page_columns += f", {cover_rank} AS cover_rank"
                    outer_order = (
                        "page.cover_rank, page.display_title COLLATE NOCASE, "
                        "page.year, page.id"
                    )
                else:
                    outer_order = (
                        "page.display_title COLLATE NOCASE DESC, page.year DESC, page.id DESC"
                        if descending
                        else "page.display_title COLLATE NOCASE, page.year, page.id"
                    )
                rows = connection.execute(
                    f"""
                    WITH page AS (
                        SELECT {page_columns}
                        FROM movies m INDEXED BY {index_name}
                        WHERE {' AND '.join(conditions)}
                        ORDER BY {page_order}
                        LIMIT ? OFFSET ?
                    )
                    SELECT m.*, v.name, v.path, v.size, v.modified, v.duration_seconds,
                           v.thumb, v.media_format, v.media_kind
                    FROM page
                    JOIN movies m ON m.id = page.id
                    JOIN videos v ON v.id = page.video_id
                    ORDER BY {outer_order}
                    """,
                    [*params, page_limit, page_offset],
                ).fetchall()
            else:
                rows = connection.execute(
                    f"""
                    SELECT m.*, v.name, v.path, v.size, v.modified, v.duration_seconds,
                           v.thumb, v.media_format, v.media_kind
                    FROM movies m
                    JOIN videos v ON v.id = m.video_id
                    WHERE {' AND '.join(conditions)}
                    ORDER BY {order}
                    LIMIT ? OFFSET ?
                    """,
                    [*params, page_limit, page_offset],
                ).fetchall()
        return [dict(row) for row in rows]

    def movie_count(
        self,
        *,
        search: str = "",
        sources: Sequence[str] = (),
        metadata_entity_id: int | None = None,
    ) -> int:
        """How many movies the same filters as :meth:`movies` select.

        Reads ``movies`` alone for the same reason the "cover" and "title"
        pages do: the join to ``videos`` bought nothing here, because a
        ``movies`` row only exists while its video is active, and it cost a
        grouped scan of the 1.08M-row table on every wall load.
        """
        source_clause, source_params = self._sources_clause(sources)
        source_clause = source_clause.replace("source IN", "m.source IN")
        conditions = [source_clause]
        params: list[Any] = list(source_params)
        if search:
            escaped = self._escape_like(search)
            conditions.append(
                "(m.display_title LIKE ? ESCAPE '\\' OR m.original_title LIKE ? ESCAPE '\\' "
                "OR EXISTS (SELECT 1 FROM movie_metadata_links search_link "
                "JOIN movie_metadata_entities search_entity ON search_entity.id = search_link.entity_id "
                "WHERE search_link.movie_id = m.id AND search_entity.name LIKE ? ESCAPE '\\'))"
            )
            params.extend([f"%{escaped}%", f"%{escaped}%", f"%{escaped}%"])
        if metadata_entity_id is not None:
            conditions.append(
                "EXISTS (SELECT 1 FROM movie_metadata_links mml "
                "WHERE mml.movie_id = m.id AND mml.entity_id = ?)"
            )
            params.append(int(metadata_entity_id))
        with self._lock, self._connect() as connection:
            row = connection.execute(
                f"""
                SELECT COUNT(*)
                FROM movies m INDEXED BY idx_movies_source_count
                WHERE {' AND '.join(conditions)}
                """,
                params,
            ).fetchone()
        return int(row[0] or 0)

    def search_media(
        self,
        *,
        search: str,
        section: str,
        sources: Sequence[str],
        duration_boundary: float = 180.0,
        limit: int = 30,
    ) -> list[dict[str, Any]]:
        """Find indexed files and paths without walking the remote libraries."""
        if not search.strip() or section not in {"short", "long", "asmr"}:
            return []
        source_clause, source_params = self._sources_clause(sources)
        escaped = self._escape_like(search.strip())
        conditions = [
            "v.active = 1",
            source_clause.replace("source IN", "v.source IN"),
            "(v.name LIKE ? ESCAPE '\\' OR v.path LIKE ? ESCAPE '\\' "
            "OR COALESCE(v.author, '') LIKE ? ESCAPE '\\')",
        ]
        params: list[Any] = [*source_params, f"%{escaped}%", f"%{escaped}%", f"%{escaped}%"]
        if section == "short":
            conditions.append("v.duration_seconds < ?")
            params.append(float(duration_boundary))
        elif section == "long":
            conditions.append("v.duration_seconds >= ?")
            params.append(float(duration_boundary))
        else:
            conditions.append(
                "EXISTS (SELECT 1 FROM asmr_author_directories d "
                "WHERE d.source = v.source AND d.author = v.author)"
            )
        params.append(max(1, min(int(limit), 100)))
        with self._lock, self._connect() as connection:
            rows = connection.execute(
                f"""
                SELECT v.* FROM videos v
                WHERE {' AND '.join(conditions)}
                ORDER BY v.modified DESC, v.id DESC
                LIMIT ?
                """,
                params,
            ).fetchall()
        return [dict(row) for row in rows]

    def search_movie_metadata_entities(
        self,
        *,
        search: str,
        sources: Sequence[str],
        limit: int = 20,
    ) -> list[dict[str, Any]]:
        if not search.strip():
            return []
        source_clause, source_params = self._sources_clause(sources)
        source_clause = source_clause.replace("source IN", "m.source IN")
        escaped = self._escape_like(search.strip())
        with self._lock, self._connect() as connection:
            rows = connection.execute(
                f"""
                SELECT e.id, e.type, e.name, COUNT(DISTINCT m.id) AS movie_count
                FROM movie_metadata_entities e
                JOIN movie_metadata_links l ON l.entity_id = e.id
                JOIN movies m ON m.id = l.movie_id
                JOIN videos v ON v.id = m.video_id AND v.active = 1
                WHERE {source_clause} AND e.name LIKE ? ESCAPE '\\'
                GROUP BY e.id, e.type, e.name
                ORDER BY movie_count DESC, e.name COLLATE NOCASE
                LIMIT ?
                """,
                [*source_params, f"%{escaped}%", max(1, min(int(limit), 100))],
            ).fetchall()
        return [dict(row) for row in rows]

    def movie_recommendations(
        self,
        movie_id: int,
        *,
        sources: Sequence[str],
        limit: int = 24,
    ) -> list[dict[str, Any]]:
        """Return recommendations using independent code/performer/genre signals.

        A shared performer must not be required together with a shared genre:
        metadata is incomplete for a portion of the catalogue. The number
        prefix is the strongest signal, followed by performers and then one or
        two useful genre overlaps. A candidate matching any one signal is
        eligible, and the ordering keeps same-code titles together.
        """
        source_clause, source_params = self._sources_clause(sources)
        source_clause = source_clause.replace("source IN", "candidate.source IN")
        with self._lock, self._connect() as connection:
            current = connection.execute(
                """
                SELECT m.id, m.code, v.name
                FROM movies m JOIN videos v ON v.id = m.video_id
                WHERE m.id = ? AND v.active = 1
                """,
                (int(movie_id),),
            ).fetchone()
            if not current:
                return []
            current_entities = connection.execute(
                """
                SELECT e.type, e.normalized_name
                FROM movie_metadata_links l
                JOIN movie_metadata_entities e ON e.id = l.entity_id
                WHERE l.movie_id = ?
                """,
                (int(movie_id),),
            ).fetchall()
            candidates = connection.execute(
                f"""
                SELECT candidate.id, candidate.code, candidate_video.name
                FROM movies candidate
                JOIN videos candidate_video ON candidate_video.id = candidate.video_id
                    AND candidate_video.active = 1
                WHERE candidate.id <> ? AND {source_clause}
                """,
                [int(movie_id), *source_params],
            ).fetchall()
            # Join the link table back to the same candidate filter instead of
            # expanding every candidate id into an ``IN`` list. Large TVBox
            # sources can contain more ids than SQLite's variable limit; the
            # old query then failed the entire recommendation request with
            # ``too many SQL variables``.
            links = connection.execute(
                f"""
                SELECT l.movie_id, e.type, e.normalized_name
                FROM movie_metadata_links l
                JOIN movie_metadata_entities e ON e.id = l.entity_id
                JOIN movies candidate ON candidate.id = l.movie_id
                JOIN videos candidate_video ON candidate_video.id = candidate.video_id
                    AND candidate_video.active = 1
                WHERE candidate.id <> ? AND {source_clause}
                """,
                [int(movie_id), *source_params],
            ).fetchall()

        current_code = str(current["code"] or "") or parse_movie_filename(str(current["name"])).code or ""
        current_prefix = current_code.rsplit("-", 1)[0].casefold() if "-" in current_code else ""
        source_sets = {
            "performer": {str(row["normalized_name"]) for row in current_entities if row["type"] == "performer"},
            "genre": {str(row["normalized_name"]) for row in current_entities if row["type"] == "genre"},
        }
        candidate_entities: dict[int, dict[str, set[str]]] = {}
        for row in links:
            candidate_entities.setdefault(int(row["movie_id"]), {}).setdefault(str(row["type"]), set()).add(
                str(row["normalized_name"])
            )

        ranked: list[dict[str, Any]] = []
        for row in candidates:
            candidate_code = str(row["code"] or "") or parse_movie_filename(str(row["name"])).code or ""
            candidate_prefix = candidate_code.rsplit("-", 1)[0].casefold() if "-" in candidate_code else ""
            entities = candidate_entities.get(int(row["id"]), {})
            performer_matches = len(source_sets["performer"] & entities.get("performer", set()))
            keyword_matches = len(source_sets["genre"] & entities.get("genre", set()))
            code_matches = int(bool(current_prefix and current_prefix == candidate_prefix))
            if not (code_matches or performer_matches or keyword_matches):
                continue
            score = float(code_matches * 100 + performer_matches * 10 + keyword_matches)
            ranked.append({
                "id": int(row["id"]),
                "code_matches": code_matches,
                "keyword_matches": keyword_matches,
                "performer_matches": performer_matches,
                "studio_matches": 0,
                "score": score,
            })
        ranked.sort(
            key=lambda item: (
                -item["code_matches"],
                -item["performer_matches"],
                -item["keyword_matches"],
                -item["id"],
            )
        )
        return ranked[: max(1, min(int(limit), 60))]

    def set_media_favorite(
        self,
        media_type: str,
        target_id: str | int,
        favorite: bool,
    ) -> bool:
        if media_type not in {"short", "long", "asmr", "movie", "drama"}:
            raise ValueError("Unsupported media type")
        key = str(target_id).strip()
        if not key or len(key) > 200:
            raise ValueError("Invalid media id")
        with self._lock, self._connect() as connection:
            if favorite:
                connection.execute(
                    """
                    INSERT INTO media_favorites(media_type, target_id)
                    VALUES(?, ?)
                    ON CONFLICT(media_type, target_id) DO NOTHING
                    """,
                    (media_type, key),
                )
            else:
                connection.execute(
                    "DELETE FROM media_favorites WHERE media_type = ? AND target_id = ?",
                    (media_type, key),
                )
            connection.commit()
        return favorite

    def is_media_favorite(self, media_type: str, target_id: str | int) -> bool:
        with self._lock, self._connect() as connection:
            row = connection.execute(
                "SELECT 1 FROM media_favorites WHERE media_type = ? AND target_id = ?",
                (media_type, str(target_id)),
            ).fetchone()
        return row is not None

    def media_favorite_map(self) -> dict[tuple[str, str], bool]:
        with self._lock, self._connect() as connection:
            rows = connection.execute(
                "SELECT media_type, target_id FROM media_favorites"
            ).fetchall()
        return {(str(row["media_type"]), str(row["target_id"])): True for row in rows}

    def media_favorite_statuses(
        self,
        media_type: str,
        target_ids: Sequence[str | int],
    ) -> set[str]:
        if media_type not in {"short", "long", "asmr", "movie", "drama"}:
            raise ValueError("Unsupported favorite media type")
        ids = tuple(dict.fromkeys(str(value).strip() for value in target_ids if str(value).strip()))
        if not ids:
            return set()
        placeholders = ", ".join("?" for _ in ids)
        with self._lock, self._connect() as connection:
            rows = connection.execute(
                f"""
                SELECT target_id FROM media_favorites
                WHERE media_type = ? AND target_id IN ({placeholders})
                """,
                [media_type, *ids],
            ).fetchall()
        return {str(row["target_id"]) for row in rows}

    def favorite_entries(
        self,
        *,
        section: str = "all",
        limit: int = 30,
        offset: int = 0,
    ) -> tuple[list[dict[str, Any]], int]:
        allowed = {
            "all": ("short", "long", "asmr", "movie", "drama"),
            "short": ("short",),
            "long": ("long",),
            "asmr": ("asmr",),
            "movie": ("movie",),
            "drama": ("drama",),
        }.get(section)
        if allowed is None:
            raise ValueError("Unsupported favorite section")
        placeholders = ", ".join("?" for _ in allowed)
        with self._lock, self._connect() as connection:
            rows = connection.execute(
                f"""
                SELECT media_type, target_id, created_at
                FROM media_favorites
                WHERE media_type IN ({placeholders})
                ORDER BY id DESC
                LIMIT ? OFFSET ?
                """,
                [*allowed, max(1, min(int(limit), 100)), max(0, int(offset))],
            ).fetchall()
            count = connection.execute(
                f"SELECT COUNT(*) FROM media_favorites WHERE media_type IN ({placeholders})",
                list(allowed),
            ).fetchone()
        return [dict(row) for row in rows], int(count[0] or 0)

    def get_app_settings(self) -> dict[str, str]:
        with self._lock, self._connect() as connection:
            rows = connection.execute("SELECT key, value FROM app_settings").fetchall()
        return {str(row["key"]): str(row["value"]) for row in rows}

    def set_app_setting(self, key: str, value: str) -> None:
        with self._lock, self._connect() as connection:
            connection.execute(
                """
                INSERT INTO app_settings(key, value) VALUES(?, ?)
                ON CONFLICT(key) DO UPDATE SET
                    value = excluded.value,
                    updated_at = CURRENT_TIMESTAMP
                """,
                (key, value),
            )
            connection.commit()

    def movie_source_counts(
        self,
        *,
        search: str = "",
        sources: Sequence[str] = (),
    ) -> dict[str, int]:
        """Count the indexed movies of every media source in one query.

        The grouped wall needs a per-source total before it decides which
        sections to render, so counting per source in the client would mean
        one round trip per section.

        ``idx_movies_source_title`` covers this count, so the grouped wall
        learns every section's size without touching ``videos``; joining it
        turned the same answer into a grouped scan of 1.08M rows.
        """
        source_clause, source_params = self._sources_clause(sources)
        source_clause = source_clause.replace("source IN", "m.source IN")
        conditions = [source_clause]
        params: list[Any] = list(source_params)
        if search:
            escaped = self._escape_like(search)
            conditions.append(
                "(m.display_title LIKE ? ESCAPE '\\' OR m.original_title LIKE ? ESCAPE '\\' "
                "OR EXISTS (SELECT 1 FROM movie_metadata_links search_link "
                "JOIN movie_metadata_entities search_entity ON search_entity.id = search_link.entity_id "
                "WHERE search_link.movie_id = m.id AND search_entity.name LIKE ? ESCAPE '\\'))"
            )
            params.extend([f"%{escaped}%", f"%{escaped}%", f"%{escaped}%"])
        with self._lock, self._connect() as connection:
            rows = connection.execute(
                f"""
                SELECT m.source AS source, COUNT(*) AS total
                FROM movies m INDEXED BY idx_movies_source_count
                WHERE {' AND '.join(conditions)}
                GROUP BY m.source
                """,
                params,
            ).fetchall()
        return {str(row["source"]): int(row["total"] or 0) for row in rows}

    def get_movie(
        self,
        movie_id: int,
        *,
        sources: Sequence[str] = (),
        with_entities: bool = False,
    ) -> dict[str, Any] | None:
        """Read one movie row.

        ``with_entities`` is opt-in because :meth:`movie_metadata_entities`
        counts how many *other* movies share each entity, which fans out over
        every link of every shared performer. That is fine for the one movie a
        detail page opens and far too expensive for the flat lists -- the wall,
        the favourites page and the recommendation strip -- that only need the
        row itself.
        """
        source_clause, source_params = self._sources_clause(sources)
        source_clause = source_clause.replace("source IN", "m.source IN")
        with self._lock, self._connect() as connection:
            row = connection.execute(
                f"""
                SELECT m.*, v.name, v.path, v.size, v.modified, v.duration_seconds,
                       v.thumb, v.media_format, v.media_kind
                FROM movies m
                JOIN videos v ON v.id = m.video_id
                WHERE m.id = ? AND v.active = 1 AND {source_clause}
                """,
                [movie_id, *source_params],
            ).fetchone()
        if not row:
            return None
        movie = dict(row)
        if with_entities:
            movie["metadata_entities"] = self.movie_metadata_entities(movie_id)
        return movie

    def movie_metadata_entities(self, movie_id: int) -> dict[str, list[dict[str, Any]]]:
        """Return clickable metadata attached to one movie, in provider order."""
        grouped = {entity_type: [] for entity_type in MOVIE_METADATA_ENTITY_TYPES}
        with self._lock, self._connect() as connection:
            rows = connection.execute(
                """
                SELECT e.id, e.type, e.name, l.position,
                       COUNT(DISTINCT CASE WHEN linked_video.id IS NOT NULL THEN linked.movie_id END)
                           AS movie_count
                FROM movie_metadata_links l
                JOIN movie_metadata_entities e ON e.id = l.entity_id
                LEFT JOIN movie_metadata_links linked ON linked.entity_id = e.id
                LEFT JOIN movies linked_movie ON linked_movie.id = linked.movie_id
                LEFT JOIN videos linked_video
                    ON linked_video.id = linked_movie.video_id AND linked_video.active = 1
                WHERE l.movie_id = ?
                GROUP BY e.id, e.type, e.name, l.position
                ORDER BY CASE e.type
                    WHEN 'year' THEN 0 WHEN 'studio' THEN 1
                    WHEN 'genre' THEN 2 ELSE 3 END,
                    l.position, e.id
                """,
                (int(movie_id),),
            ).fetchall()
        for row in rows:
            grouped[str(row["type"])].append(
                {
                    "id": int(row["id"]),
                    "type": str(row["type"]),
                    "name": str(row["name"]),
                    "movie_count": int(row["movie_count"] or 0),
                }
            )
        return grouped

    def movie_metadata_entity(
        self,
        entity_id: int,
        *,
        sources: Sequence[str] = (),
    ) -> dict[str, Any] | None:
        source_clause, source_params = self._sources_clause(sources)
        source_clause = source_clause.replace("source IN", "m.source IN")
        with self._lock, self._connect() as connection:
            row = connection.execute(
                f"""
                SELECT e.id, e.type, e.name, COUNT(DISTINCT m.id) AS movie_count
                FROM movie_metadata_entities e
                LEFT JOIN movie_metadata_links l ON l.entity_id = e.id
                LEFT JOIN movies m ON m.id = l.movie_id
                LEFT JOIN videos v ON v.id = m.video_id AND v.active = 1
                WHERE e.id = ? AND (m.id IS NULL OR ({source_clause} AND v.id IS NOT NULL))
                GROUP BY e.id, e.type, e.name
                """,
                [int(entity_id), *source_params],
            ).fetchone()
        if not row:
            return None
        return {
            "id": int(row["id"]),
            "type": str(row["type"]),
            "name": str(row["name"]),
            "movie_count": int(row["movie_count"] or 0),
        }

    def set_movie_favorite(self, video_id: int, favorite: bool) -> bool:
        """Add or drop one title from the account-wide favourites list.

        One list for the account, kept beside the library rather than on the
        phone, so a second device and a reinstall both see the same hearts.
        """
        with self._lock, self._connect() as connection:
            if favorite:
                connection.execute(
                    """
                    INSERT INTO movie_favorites(video_id, created_at)
                    VALUES(?, CURRENT_TIMESTAMP)
                    ON CONFLICT(video_id) DO NOTHING
                    """,
                    (int(video_id),),
                )
                connection.execute(
                    """
                    INSERT INTO media_favorites(media_type, target_id)
                    SELECT 'movie', CAST(id AS TEXT) FROM movies WHERE video_id = ?
                    ON CONFLICT(media_type, target_id) DO NOTHING
                    """,
                    (int(video_id),),
                )
            else:
                connection.execute(
                    "DELETE FROM movie_favorites WHERE video_id = ?",
                    (int(video_id),),
                )
                connection.execute(
                    """
                    DELETE FROM media_favorites
                    WHERE media_type = 'movie' AND target_id IN (
                        SELECT CAST(id AS TEXT) FROM movies WHERE video_id = ?
                    )
                    """,
                    (int(video_id),),
                )
            connection.commit()
        return bool(favorite)

    def is_movie_favorite(self, video_id: int) -> bool:
        with self._lock, self._connect() as connection:
            row = connection.execute(
                "SELECT 1 FROM movie_favorites WHERE video_id = ?",
                (int(video_id),),
            ).fetchone()
        return row is not None

    def favorite_movies(
        self,
        *,
        sources: Sequence[str] = (),
        limit: int = 24,
        offset: int = 0,
    ) -> list[dict[str, Any]]:
        """The hearted titles, most recently hearted first.

        The row shape matches :meth:`movies` so the favourites page draws it
        with the grid the library pages already use. Ordering is by the
        favourite's own row id rather than its timestamp: two hearts tapped in
        the same second still land in the order they were tapped, and the
        newest always leads.
        """
        source_clause, source_params = self._sources_clause(sources)
        source_clause = source_clause.replace("source IN", "m.source IN")
        with self._lock, self._connect() as connection:
            rows = connection.execute(
                f"""
                SELECT m.*, v.name, v.path, v.size, v.modified, v.duration_seconds,
                       v.thumb, v.media_format, v.media_kind,
                       f.created_at AS favorited_at
                FROM movie_favorites f
                JOIN movies m ON m.video_id = f.video_id
                JOIN videos v ON v.id = m.video_id
                WHERE v.active = 1 AND {source_clause}
                ORDER BY f.id DESC
                LIMIT ? OFFSET ?
                """,
                [*source_params, max(1, int(limit)), max(0, int(offset))],
            ).fetchall()
        return [dict(row) for row in rows]

    def favorite_movie_count(self, *, sources: Sequence[str] = ()) -> int:
        source_clause, source_params = self._sources_clause(sources)
        source_clause = source_clause.replace("source IN", "m.source IN")
        with self._lock, self._connect() as connection:
            row = connection.execute(
                f"""
                SELECT COUNT(*)
                FROM movie_favorites f
                JOIN movies m ON m.video_id = f.video_id
                JOIN videos v ON v.id = m.video_id
                WHERE v.active = 1 AND {source_clause}
                """,
                list(source_params),
            ).fetchone()
        return int(row[0] or 0)

    def remember_movie_image_failure(self, url: str, *, ttl_seconds: int) -> None:
        """Record that one artwork URL could not be fetched.

        The picture proxy answers 502 for a dead cover and the wall then draws
        an empty placeholder, so the ranking in :meth:`movies` needs to know
        which declared covers are actually dead. This is that ledger.

        The verdict is also stamped onto the ``movies`` rows that declare the
        URL, because the wall reads its order straight from
        ``idx_movies_cover_order`` and an index cannot consult a second table.
        Only the rows whose cover the client would actually ask for are
        stamped, which is the same expression :meth:`movies` ranks on.
        """
        target = str(url or "").strip()
        if not target:
            return
        expires_at = int(time.time()) + max(60, int(ttl_seconds))
        with self._lock, self._connect() as connection:
            connection.execute(
                """
                INSERT INTO movie_image_failures(url, failed_at, expires_at)
                VALUES(?, CURRENT_TIMESTAMP, ?)
                ON CONFLICT(url) DO UPDATE SET
                    failed_at = CURRENT_TIMESTAMP,
                    expires_at = excluded.expires_at
                """,
                (target, expires_at),
            )
            connection.execute(
                """
                UPDATE movies
                SET cover_failed_until = ?
                WHERE cover_failed_until IS NOT ?
                  AND (CASE WHEN TRIM(COALESCE(poster_url, '')) <> ''
                            THEN poster_url ELSE backdrop_url END) = ?
                """,
                (expires_at, expires_at, target),
            )
            # Cover availability changes the ordering of the cached catalogue,
            # even though it is not a media-row mutation recorded in the sync
            # log. Advance the cheap read-model version so wall caches expire.
            connection.execute(
                "UPDATE catalog_sync_state SET revision = revision + 1 WHERE id = 1"
            )
            connection.commit()

    def forget_movie_image_failure(self, url: str) -> None:
        """Drop one URL from the ledger: it served a picture after all."""
        target = str(url or "").strip()
        if not target:
            return
        with self._lock, self._connect() as connection:
            connection.execute(
                "DELETE FROM movie_image_failures WHERE url = ?",
                (target,),
            )
            connection.execute(
                """
                UPDATE movies
                SET cover_failed_until = NULL
                WHERE cover_failed_until IS NOT NULL
                  AND (CASE WHEN TRIM(COALESCE(poster_url, '')) <> ''
                            THEN poster_url ELSE backdrop_url END) = ?
                """,
                (target,),
            )
            connection.execute(
                "UPDATE catalog_sync_state SET revision = revision + 1 WHERE id = 1"
            )
            connection.commit()

    def movie_image_failed_urls(self) -> set[str]:
        """Every unexpired failure, for priming the proxy's own memory."""
        with self._lock, self._connect() as connection:
            rows = connection.execute(
                """
                SELECT url FROM movie_image_failures
                WHERE expires_at > CAST(strftime('%s', 'now') AS INTEGER)
                """,
            ).fetchall()
        return {str(row["url"]) for row in rows}

    def purge_expired_movie_image_failures(self) -> int:
        """Drop failure rows whose backoff window has already elapsed.

        The ledger exists to stop the proxy re-asking a host that just refused
        a picture; once the window lapses the row says nothing, and a library
        that re-matches its artwork would otherwise leave one behind per URL it
        will never use again.

        ``movies.cover_failed_until`` mirrors the same window so the wall can
        read its ranking from an index, so the stamps are lifted on the same
        pass - otherwise a cover the host serves again would stay at the back of
        the wall for as long as the row lived.
        """
        with self._lock, self._connect() as connection:
            cursor = connection.execute(
                """
                DELETE FROM movie_image_failures
                WHERE expires_at <= CAST(strftime('%s', 'now') AS INTEGER)
                """,
            )
            connection.execute(
                """
                UPDATE movies
                SET cover_failed_until = NULL
                WHERE cover_failed_until IS NOT NULL
                  AND cover_failed_until <= CAST(strftime('%s', 'now') AS INTEGER)
                """
            )
            if cursor.rowcount or connection.total_changes:
                connection.execute(
                    "UPDATE catalog_sync_state SET revision = revision + 1 WHERE id = 1"
                )
            connection.commit()
        return int(cursor.rowcount or 0)

    def movie_artwork_urls(self) -> set[str]:
        """Every artwork URL the image endpoints can still be asked to serve.

        The complement of this set is what a cache sweep is allowed to delete:
        a blob whose key no catalogue row can produce is unreachable by
        construction, because the only way to mint a key is to look a URL up in
        one of these three columns. Both cover columns are listed rather than
        just the one the wall reads, since the detail page asks for the other.
        """
        urls: set[str] = set()
        with self._lock, self._connect() as connection:
            for table, column in (
                ("movies", "poster_url"),
                ("movies", "backdrop_url"),
                ("dramas", "poster_url"),
            ):
                rows = connection.execute(
                    f"""
                    SELECT DISTINCT {column} AS url FROM {table}
                    WHERE COALESCE({column}, '') <> ''
                    """,  # noqa: S608 - table and column are literals above
                ).fetchall()
                urls.update(str(row["url"]) for row in rows)
        return urls

    def movie_artwork_batch(
        self,
        *,
        after_id: int,
        limit: int,
        sources: Sequence[str] = (),
    ) -> list[dict[str, Any]]:
        """The next slice of catalogued covers, in id order, for a cache sweep.

        Paged by primary key rather than by URL so a sweep can be interrupted at
        any point and resumed exactly where it stopped, and so a catalogue that
        gains rows while it runs is picked up on the next pass instead of
        invalidating the cursor.
        """
        source_clause = ""
        params: list[Any] = [int(after_id)]
        selected_sources = tuple(dict.fromkeys(str(source) for source in sources if source))
        if selected_sources:
            placeholders = ", ".join("?" for _ in selected_sources)
            source_clause = f" AND m.source IN ({placeholders})"
            params.extend(selected_sources)
        params.append(max(1, int(limit)))
        with self._lock, self._connect() as connection:
            rows = connection.execute(
                f"""
                SELECT m.id, m.poster_url, m.backdrop_url
                FROM movies m
                JOIN videos v ON v.id = m.video_id
                WHERE v.active = 1 AND m.id > ?
                  {source_clause}
                  AND (COALESCE(m.poster_url, '') <> ''
                       OR COALESCE(m.backdrop_url, '') <> '')
                ORDER BY m.id
                LIMIT ?
                """,
                params,
            ).fetchall()
        return [dict(row) for row in rows]

    # A title counts as watched once the player reached the very end of it. The
    # margin absorbs the trailing seconds players routinely skip, and keeps a
    # finished title from parking itself at the front of "continue watching"
    # because the last report happened to be at 99% of the file.
    WATCH_COMPLETE_RATIO = 0.95

    def record_watch_progress(
        self,
        *,
        video_id: int,
        position_ms: int,
        duration_ms: int,
    ) -> dict[str, int]:
        """Store where one device left off, without touching playback.

        One row per media row: the new devices on the same account agree on a
        position instead of keeping parallel copies of it, and the row survives
        a reinstall because it lives with the library rather than the phone.
        """
        position = max(0, int(position_ms))
        duration = max(0, int(duration_ms))
        if duration > 0:
            position = min(position, duration)
        completed = int(
            duration > 0 and position >= duration * self.WATCH_COMPLETE_RATIO
        )
        with self._lock, self._connect() as connection:
            connection.execute(
                """
                INSERT INTO watch_progress(
                    video_id, position_ms, duration_ms, completed, updated_at
                )
                VALUES(?, ?, ?, ?, CURRENT_TIMESTAMP)
                ON CONFLICT(video_id) DO UPDATE SET
                    position_ms = excluded.position_ms,
                    duration_ms = excluded.duration_ms,
                    completed = excluded.completed,
                    updated_at = CURRENT_TIMESTAMP
                """,
                (int(video_id), position, duration, completed),
            )
            connection.commit()
        return {
            "videoId": int(video_id),
            "positionMs": position,
            "durationMs": duration,
            "completed": completed,
        }

    def recent_movies(
        self,
        *,
        sources: Sequence[str] = (),
        limit: int = 10,
    ) -> list[dict[str, Any]]:
        """The films the user is part-way through, most recent first.

        The row shape matches :meth:`movies` so the wall renders these tiles
        with the code it already has; the position rides along so tapping a
        tile resumes instead of restarting.
        """
        source_clause, source_params = self._sources_clause(sources)
        source_clause = source_clause.replace("source IN", "m.source IN")
        with self._lock, self._connect() as connection:
            rows = connection.execute(
                f"""
                SELECT m.*, v.name, v.path, v.size, v.modified, v.duration_seconds,
                       v.thumb, v.media_format, v.media_kind,
                       w.position_ms AS resume_position_ms,
                       w.duration_ms AS watched_duration_ms,
                       w.updated_at AS watched_at
                FROM watch_progress w
                JOIN movies m ON m.video_id = w.video_id
                JOIN videos v ON v.id = m.video_id
                WHERE w.completed = 0 AND v.active = 1 AND {source_clause}
                ORDER BY w.updated_at DESC, w.video_id DESC
                LIMIT ?
                """,
                [*source_params, max(1, int(limit))],
            ).fetchall()
        return [dict(row) for row in rows]

    def recent_dramas(
        self,
        *,
        sources: Sequence[str] = (),
        limit: int = 10,
    ) -> list[dict[str, Any]]:
        """The series the user watched most recently, one row per series.

        Every episode shares its series id, so only the most recent position of
        each series is interesting: it names both the series to show and the
        episode to resume. A finished episode does *not* drop the series the way
        a finished film leaves ``recent_movies``: an episode of a short drama is
        minutes long, so watching one through is how a viewer normally leaves a
        show, and the strip is the row they come back to in order to carry on.
        The caller advances a finished episode to the next one; all this query
        has to report is which episode came last and whether it was seen
        through.
        """
        source_clause, source_params = self._sources_clause(sources)
        source_clause = source_clause.replace("source IN", "v.source IN")
        with self._lock, self._connect() as connection:
            rows = connection.execute(
                f"""
                WITH ranked AS (
                    SELECT v.series_id AS series_id,
                           w.video_id AS video_id,
                           w.position_ms AS resume_position_ms,
                           w.duration_ms AS watched_duration_ms,
                           w.completed AS completed,
                           w.updated_at AS watched_at,
                           ROW_NUMBER() OVER (
                               PARTITION BY v.series_id
                               ORDER BY w.updated_at DESC, w.video_id DESC
                           ) AS recency
                    FROM watch_progress w
                    JOIN videos v ON v.id = w.video_id
                    WHERE v.active = 1 AND v.series_id IS NOT NULL
                      AND {source_clause}
                )
                SELECT d.*, ranked.video_id AS resume_video_id,
                       resume_video.thumb AS resume_thumb,
                       ranked.resume_position_ms, ranked.watched_duration_ms,
                       ranked.completed AS resume_completed,
                       ranked.watched_at
                FROM ranked
                JOIN dramas d ON d.id = ranked.series_id
                JOIN videos resume_video ON resume_video.id = ranked.video_id
                WHERE ranked.recency = 1 AND d.episode_count > 0
                ORDER BY ranked.watched_at DESC, ranked.video_id DESC
                LIMIT ?
                """,
                [*source_params, max(1, int(limit))],
            ).fetchall()
        return [dict(row) for row in rows]

    def movie_metadata_candidates(
        self,
        *,
        sources: Sequence[str] = (),
        force: bool = False,
    ) -> list[dict[str, Any]]:
        source_clause, source_params = self._sources_clause(sources)
        source_clause = source_clause.replace("source IN", "m.source IN")
        # A normal pass re-reads everything the catalogue has not resolved yet,
        # every row a retired scraper filled in, and every row the catalogue
        # matched but could not hand artwork to. That last group is the reason a
        # rescan has to be more than "retry the misses": the catalogue gains
        # covers for titles it already knows, and a row stamped matched carries
        # an empty poster that no amount of scanning would ever look at again.
        # Leaving the retired scrapers out of the pass is what let a stale
        # provider's cover sit in a library forever.
        status_clause = (
            ""
            if force
            else (
                "AND (m.match_status IN ('pending', 'ambiguous', 'unmatched')"
                " OR (m.match_status = 'matched' AND COALESCE(m.poster_url, '') = '')"
                " OR (m.metadata_provider IS NOT NULL AND m.metadata_provider <> 'shared'))"
            )
        )
        with self._lock, self._connect() as connection:
            rows = connection.execute(
                f"""
                SELECT m.*, v.name, v.path AS media_path
                FROM movies m
                JOIN videos v ON v.id = m.video_id
                WHERE v.active = 1 AND {source_clause} {status_clause}
                ORDER BY CASE m.match_status WHEN 'pending' THEN 0 ELSE 1 END, m.id
                """,
                source_params,
            ).fetchall()
        return [dict(row) for row in rows]

    def movie_metadata_summary(
        self,
        *,
        sources: Sequence[str] = (),
    ) -> dict[str, int | None]:
        if not sources:
            return {
                "total": 0,
                "pending": 0,
                "matched": 0,
                "ambiguous": 0,
                "unmatched": 0,
                "lastSuccess": None,
            }
        source_clause, source_params = self._sources_clause(sources)
        source_clause = source_clause.replace("source IN", "m.source IN")
        with self._lock, self._connect() as connection:
            row = connection.execute(
                f"""
                SELECT
                    COUNT(*) AS total,
                    SUM(CASE WHEN m.match_status = 'pending' THEN 1 ELSE 0 END) AS pending,
                    SUM(CASE WHEN m.match_status IN ('matched', 'manual') THEN 1 ELSE 0 END) AS matched,
                    SUM(CASE WHEN m.match_status = 'ambiguous' THEN 1 ELSE 0 END) AS ambiguous,
                    SUM(CASE WHEN m.match_status = 'unmatched' THEN 1 ELSE 0 END) AS unmatched,
                    MAX(CAST(strftime('%s', m.scraped_at) AS INTEGER)) AS last_success
                FROM movies m
                JOIN videos v ON v.id = m.video_id
                WHERE v.active = 1 AND {source_clause}
                """,
                source_params,
            ).fetchone()
        summary: dict[str, int | None] = {
            key: int(row[key] or 0)
            for key in ("total", "pending", "matched", "ambiguous", "unmatched")
        }
        summary["lastSuccess"] = int(row["last_success"]) if row["last_success"] else None
        return summary

    def movie_metadata_pending_sources(self) -> list[str]:
        """Movie sources that still hold rows the cover pass has not resolved.

        The cover pass is single-flight, so a request that arrives while it runs
        is queued in memory. A restart loses that queue, and a library whose
        scan finished during the previous process is exactly the one that would
        stay coverless forever: the rows are already in the database, and
        nothing else in the app would ever look at them again.
        """
        with self._lock, self._connect() as connection:
            rows = connection.execute(
                """
                SELECT DISTINCT m.source AS source
                FROM movies m
                JOIN videos v ON v.id = m.video_id
                WHERE v.active = 1
                  AND (
                      m.match_status IN ('pending', 'ambiguous')
                      OR (m.match_status = 'matched' AND COALESCE(m.poster_url, '') = '')
                  )
                ORDER BY m.source
                """
            ).fetchall()
        return [str(row["source"]) for row in rows]

    def update_movie_metadata(
        self,
        movie_id: int,
        *,
        metadata_entities: dict[str, Sequence[Any]] | None = None,
        **values: Any,
    ) -> None:
        allowed = {
            "display_title", "normalized_title", "original_title", "year", "overview",
            "poster_url", "backdrop_url", "rating", "runtime_minutes", "tmdb_id",
            "metadata_provider", "release_date", "match_status", "match_confidence",
        }
        updates = {key: value for key, value in values.items() if key in allowed}
        if not updates and metadata_entities is None:
            return
        with self._lock, self._connect() as connection:
            if updates:
                updates["scraped_at"] = "CURRENT_TIMESTAMP"
                assignments = ", ".join(
                    f"{key} = {value}" if value == "CURRENT_TIMESTAMP" else f"{key} = ?"
                    for key, value in updates.items()
                )
                params = [value for value in updates.values() if value != "CURRENT_TIMESTAMP"]
                params.append(movie_id)
                connection.execute(
                    f"UPDATE movies SET {assignments}, updated_at = CURRENT_TIMESTAMP WHERE id = ?",
                    params,
                )
            if metadata_entities is not None:
                connection.execute(
                    "DELETE FROM movie_metadata_links WHERE movie_id = ?",
                    (int(movie_id),),
                )
                for entity_type in MOVIE_METADATA_ENTITY_TYPES:
                    seen: set[str] = set()
                    position = 0
                    for raw_name in metadata_entities.get(entity_type, ()):
                        name = " ".join(str(raw_name or "").strip().split())
                        normalized = normalize_metadata_entity_name(name)
                        if not normalized or normalized in seen:
                            continue
                        seen.add(normalized)
                        connection.execute(
                            """
                            INSERT INTO movie_metadata_entities(type, name, normalized_name)
                            VALUES(?, ?, ?)
                            ON CONFLICT(type, normalized_name) DO UPDATE SET name = excluded.name
                            """,
                            (entity_type, name, normalized),
                        )
                        entity_row = connection.execute(
                            "SELECT id FROM movie_metadata_entities WHERE type = ? AND normalized_name = ?",
                            (entity_type, normalized),
                        ).fetchone()
                        connection.execute(
                            "INSERT INTO movie_metadata_links(movie_id, entity_id, position) VALUES(?, ?, ?)",
                            (int(movie_id), int(entity_row["id"]), position),
                        )
                        position += 1
                connection.execute(
                    """
                    DELETE FROM movie_metadata_entities
                    WHERE NOT EXISTS (
                        SELECT 1 FROM movie_metadata_links l
                        WHERE l.entity_id = movie_metadata_entities.id
                    )
                    """
                )

    def seed_media_sources(self, sources: Iterable[dict[str, Any]]) -> None:
        records = list(sources)
        with self._lock, self._connect() as connection:
            deleted_ids = {
                str(row["id"])
                for row in connection.execute("SELECT id FROM deleted_media_sources").fetchall()
            }
            seeded = [
                self._source_record(source)
                for source in records
                if source["id"] not in deleted_ids
            ]
            # Seeding is keyed on the row id, but ``media_sources`` also carries
            # a natural UNIQUE key over ``(base_url, root_paths, section)``. A
            # default source the user already added under their own id - the 91
            # drama site is the common case - therefore collided on every boot
            # and took the whole application down. Skip a seed whose natural key
            # is already owned by a different row instead of failing startup.
            existing_keys = {
                (str(row["base_url"]), str(row["root_paths"]), str(row["section"]))
                for row in connection.execute(
                    "SELECT base_url, root_paths, section FROM media_sources"
                ).fetchall()
            }
            pending: list[dict[str, Any]] = []
            for record in seeded:
                key = (record["base_url"], record["root_paths"], record["section"])
                if key in existing_keys:
                    continue
                existing_keys.add(key)
                pending.append(record)
            connection.executemany(
                """
                INSERT INTO media_sources(
                    id, name, provider, base_url, root_path, root_paths, excluded_paths, section,
                    scan_mode, anonymous, token, username, password, enabled
                )
                VALUES(
                    :id, :name, :provider, :base_url, :root_path, :root_paths,
                    :excluded_paths, :section,
                    :scan_mode, :anonymous, :token, :username, :password, :enabled
                )
                ON CONFLICT(id) DO NOTHING
                """,
                pending,
            )
            # The built-in ASMR source used the shallow ``authors`` traversal
            # before nested author folders were supported. Existing databases
            # do not receive the new default through INSERT ... DO NOTHING, so
            # upgrade that legacy row once while leaving user-created sources
            # and the separate asmr6 source untouched.
            asmr = next((source for source in records if source["id"] == "asmr"), None)
            if asmr and str(asmr.get("scan_mode") or "") == "authors_recursive":
                connection.execute(
                    """
                    UPDATE media_sources
                    SET scan_mode = 'authors_recursive'
                    WHERE id = 'asmr'
                      AND section = 'asmr'
                      AND scan_mode = 'authors'
                    """
                )
            asmr6 = next((source for source in records if source["id"] == "asmr6"), None)
            if asmr6:
                root = "/" + str(asmr6["root_path"]).strip("/")
                connection.execute(
                    """
                    UPDATE videos
                    SET source = 'asmr6'
                    WHERE source = 'asmr' AND (path = ? OR path LIKE ?)
                    """,
                    (root, f"{root}/%"),
                )

    def add_media_source(self, source: dict[str, Any]) -> dict[str, Any]:
        record = self._source_record(
            {**source, "id": source.get("id") or f"source-{secrets.token_hex(6)}"}
        )
        with self._lock, self._connect() as connection:
            # A new library belongs at the end of its own section, not at the
            # top: ``sort_order`` defaults to zero, and every existing row has
            # been numbered, so the next free slot has to be asked for.
            row = connection.execute(
                "SELECT COALESCE(MAX(sort_order), -1) + 1 FROM media_sources WHERE section = ?",
                (record["section"],),
            ).fetchone()
            record["sort_order"] = int(row[0] or 0)
            connection.execute(
                """
                INSERT INTO media_sources(
                    id, name, provider, base_url, root_path, root_paths, excluded_paths, section,
                    scan_mode, anonymous, token, username, password, enabled,
                    sort_order, parent_source_id, virtual_category_id,
                    virtual_category_name, virtual_category_type, config_json,
                    latency_ms, circuit_state, fail_count, cooldown_until, quality
                )
                VALUES(
                    :id, :name, :provider, :base_url, :root_path, :root_paths,
                    :excluded_paths, :section,
                    :scan_mode, :anonymous, :token, :username, :password, :enabled,
                    :sort_order, :parent_source_id, :virtual_category_id,
                    :virtual_category_name, :virtual_category_type, :config_json,
                    :latency_ms, :circuit_state, :fail_count, :cooldown_until, :quality
                )
                """,
                record,
            )
        return self.get_media_source(str(record["id"])) or record

    def update_media_source(self, source_id: str, values: dict[str, Any]) -> dict[str, Any] | None:
        allowed = {
            "name",
            "provider",
            "base_url",
            "root_path",
            "root_paths",
            "excluded_paths",
            "section",
            "scan_mode",
            "anonymous",
            "token",
            "username",
            "password",
            "enabled",
            "parent_source_id",
            "virtual_category_id",
            "virtual_category_name",
            "virtual_category_type",
            "quality",
            "latency_ms",
            "circuit_state",
            "fail_count",
            "cooldown_until",
        }
        updates = {key: value for key, value in values.items() if key in allowed}
        if not updates:
            return self.get_media_source(source_id)
        if "root_paths" in updates:
            roots = normalize_root_paths(updates["root_paths"])
            updates["root_paths"] = json.dumps(roots)
            # The first root is mirrored into the legacy column so nothing that
            # still reads a single path can disagree with the list.
            updates["root_path"] = roots[0]
        elif "root_path" in updates:
            # A caller that names a single folder means exactly that folder.
            # Keeping the old list around would leave the row describing a
            # library the user has since replaced, and the next scan would
            # resume the traversal of the folder that is no longer configured.
            roots = normalize_root_paths(updates["root_path"])
            updates["root_path"] = roots[0]
            updates["root_paths"] = json.dumps(roots)
        if "excluded_paths" in updates:
            roots = normalize_root_paths(
                updates.get("root_paths"),
                fallback=updates.get("root_path") or "/",
            )
            try:
                excluded = normalize_excluded_paths(updates["excluded_paths"], roots=roots)
            except ValueError as exc:
                raise ValueError(str(exc)) from exc
            updates["excluded_paths"] = json.dumps(excluded, ensure_ascii=False)
        if "anonymous" in updates:
            updates["anonymous"] = int(bool(updates["anonymous"]))
        if "enabled" in updates:
            updates["enabled"] = int(bool(updates["enabled"]))
        assignments = ", ".join(f"{key} = ?" for key in updates)
        with self._lock, self._connect() as connection:
            connection.execute("BEGIN IMMEDIATE")
            connection.execute(
                f"UPDATE media_sources SET {assignments}, updated_at = CURRENT_TIMESTAMP WHERE id = ?",
                [*updates.values(), source_id],
            )
            if "excluded_paths" in updates:
                for path in json.loads(str(updates["excluded_paths"])):
                    escaped = path.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
                    connection.execute(
                        """
                        UPDATE videos SET active = 0
                        WHERE source = ? AND active = 1
                          AND (path = ? OR path LIKE ? ESCAPE '\\')
                        """,
                        (source_id, path, f"{escaped}/%"),
                    )
                    connection.execute(
                        """
                        DELETE FROM asmr_author_directories
                        WHERE source = ? AND (path = ? OR path LIKE ? ESCAPE '\\')
                        """,
                        (source_id, path, f"{escaped}/%"),
                    )
            connection.commit()
        return self.get_media_source(source_id)

    def find_media_source_by_key(
        self,
        base_url: str,
        root_paths: Any,
        section: str,
    ) -> dict[str, Any] | None:
        """Resolve a source by its natural UNIQUE key, not by generated id.

        TVBox child ids are derived from category slugs, so an upstream rename
        can produce a fresh id for a category whose ``(base_url, root_paths,
        section)`` row already exists under the old id. Without this lookup the
        retry INSERT hits the UNIQUE constraint and the whole scan aborts.
        """
        roots = json.dumps(normalize_root_paths(root_paths))
        with self._connect() as connection:
            row = connection.execute(
                """
                SELECT * FROM media_sources
                WHERE base_url = ? AND root_paths = ? AND section = ?
                LIMIT 1
                """,
                (base_url, roots, section),
            ).fetchone()
        return dict(row) if row else None

    def delete_media_source(self, source_id: str) -> bool:
        with self._lock, self._connect() as connection:
            connection.execute("BEGIN IMMEDIATE")
            existing = connection.execute(
                "SELECT id, section FROM media_sources WHERE id = ?", (source_id,)
            ).fetchone()
            if not existing:
                connection.rollback()
                return False
            connection.execute(
                "DELETE FROM tvbox_category_snapshots WHERE source_id = ?",
                (source_id,),
            )
            connection.execute("DELETE FROM movies WHERE source = ?", (source_id,))
            connection.execute("DELETE FROM dramas WHERE source = ?", (source_id,))
            connection.execute("DELETE FROM asmr_author_directories WHERE source = ?", (source_id,))
            # Watch history follows its rows out: a removed library must not
            # keep feeding "recently played" entries whose media is gone.
            connection.execute(
                """
                DELETE FROM watch_progress
                WHERE video_id IN (SELECT id FROM videos WHERE source = ?)
                """,
                (source_id,),
            )
            connection.execute("DELETE FROM videos WHERE source = ?", (source_id,))
            # A removed library must not leave its traversal history behind:
            # orphaned jobs kept reporting a half-finished scan for a source the
            # management screen no longer knows about.
            connection.execute(
                """
                DELETE FROM media_scan_directories
                WHERE job_id IN (SELECT id FROM media_scan_jobs WHERE source = ?)
                """,
                (source_id,),
            )
            connection.execute(
                "DELETE FROM media_scan_jobs WHERE source = ?", (source_id,)
            )
            # A removed TVBox source must not leave its generated category
            # libraries behind; they only exist to present that source's feed.
            child_sources = [
                {"id": str(row["id"]), "section": str(row["section"])}
                for row in connection.execute(
                    "SELECT id, section FROM media_sources WHERE parent_source_id = ?",
                    (source_id,),
                ).fetchall()
            ]
            for child in child_sources:
                child_id = child["id"]
                connection.execute(
                    "DELETE FROM tvbox_category_snapshots WHERE source_id = ?",
                    (child_id,),
                )
                connection.execute("DELETE FROM movies WHERE source = ?", (child_id,))
                connection.execute("DELETE FROM dramas WHERE source = ?", (child_id,))
                connection.execute("DELETE FROM asmr_author_directories WHERE source = ?", (child_id,))
                connection.execute(
                    "DELETE FROM watch_progress WHERE video_id IN (SELECT id FROM videos WHERE source = ?)",
                    (child_id,),
                )
                connection.execute("DELETE FROM videos WHERE source = ?", (child_id,))
                connection.execute(
                    """
                    DELETE FROM media_scan_directories
                    WHERE job_id IN (SELECT id FROM media_scan_jobs WHERE source = ?)
                    """,
                    (child_id,),
                )
                connection.execute("DELETE FROM media_scan_jobs WHERE source = ?", (child_id,))
                connection.execute(
                    "INSERT OR REPLACE INTO deleted_media_sources(id, section) VALUES(?, ?)",
                    (child_id, child["section"]),
                )
                connection.execute("DELETE FROM media_sources WHERE id = ?", (child_id,))
            connection.execute(
                "INSERT OR REPLACE INTO deleted_media_sources(id, section) VALUES(?, ?)",
                (source_id, str(existing["section"])),
            )
            connection.execute("DELETE FROM media_sources WHERE id = ?", (source_id,))
            connection.commit()
        return True

    def get_media_source(self, source_id: str) -> dict[str, Any] | None:
        with self._lock, self._connect() as connection:
            row = connection.execute(
                "SELECT * FROM media_sources WHERE id = ?",
                (source_id,),
            ).fetchone()
        return self._normalize_source(row) if row else None

    def list_media_sources(
        self,
        *,
        include_disabled: bool = True,
        stats: dict[str, dict[str, int]] | None = None,
    ) -> list[dict[str, Any]]:
        """List every configured library, newest sort order last.

        Per-source file counts come from :meth:`stats_by_source`. Callers that
        already asked for that aggregate -- the management status endpoint asks
        for it on the same request -- pass it in as ``stats`` so the counts are
        not recomputed. Recomputing them meant a second full scan of ``videos``
        grouped by source on every management refresh.
        """
        enabled_clause = "" if include_disabled else "WHERE s.enabled = 1"
        with self._lock, self._connect() as connection:
            rows = connection.execute(
                f"""
                SELECT s.*
                FROM media_sources s
                {enabled_clause}
                -- ``sort_order`` is the order the user dragged the libraries
                -- into; the timestamp and rowid only break ties for rows that
                -- never took part in a reorder, so sections keep the order
                -- they were added in until somebody changes it.
                ORDER BY s.section, s.sort_order, s.created_at, s.rowid
                """
            ).fetchall()
        counts = self.stats_by_source() if stats is None else stats
        sources: list[dict[str, Any]] = []
        for row in rows:
            source = self._normalize_source(row)
            entry = counts.get(str(source["id"])) or {}
            source["videos"] = int(entry.get("videos") or 0)
            source["bytes"] = int(entry.get("bytes") or 0)
            sources.append(source)
        return sources

    def source_ids_for_section(self, section: str) -> tuple[str, ...]:
        with self._lock, self._connect() as connection:
            rows = connection.execute(
                """
                SELECT id FROM media_sources
                WHERE section = ? AND enabled = 1
                ORDER BY sort_order, created_at, rowid
                """,
                (section,),
            ).fetchall()
        return tuple(str(row["id"]) for row in rows)

    def tvbox_child_source_ids(self) -> frozenset[str]:
        with self._lock, self._connect() as connection:
            rows = connection.execute(
                """
                SELECT id FROM media_sources
                WHERE parent_source_id IS NOT NULL AND parent_source_id != ''
                """
            ).fetchall()
        return frozenset(str(row["id"]) for row in rows)

    def tvbox_child_source_ids_by_priority(self) -> tuple[str, ...]:
        """Return TVBox libraries newest source group first.

        A cover warmer must give recently added network sources a chance before
        revisiting an older TVBox source. Sorting by the parent source creation
        time keeps all categories of one source together while still allowing a
        new source to reach the front of the queue without hard-coded IDs.
        """
        with self._lock, self._connect() as connection:
            rows = connection.execute(
                """
                SELECT child.id
                FROM media_sources child
                JOIN media_sources parent ON parent.id = child.parent_source_id
                WHERE child.parent_source_id IS NOT NULL
                  AND child.parent_source_id != ''
                  AND child.section = 'movie'
                ORDER BY parent.created_at DESC,
                         parent.sort_order DESC,
                         child.sort_order,
                         child.created_at,
                         child.rowid
                """
            ).fetchall()
        return tuple(str(row["id"]) for row in rows)

    def delete_tvbox_children_not_in(
        self,
        source_id: str,
        keep_ids: Sequence[str],
    ) -> int:
        keep = set(keep_ids)
        with self._lock, self._connect() as connection:
            rows = connection.execute(
                "SELECT id FROM media_sources WHERE parent_source_id = ?",
                (source_id,),
            ).fetchall()
            removed = 0
            for row in rows:
                child_id = str(row["id"])
                if child_id in keep:
                    continue
                if self.delete_media_source(child_id):
                    removed += 1
            return removed

    def remove_legacy_cr_drama_sources(self) -> int:
        """Remove the explicitly replaced CR short-drama libraries once.

        This is intentionally narrow: a user-created drama source must remain
        untouched unless its name or configured root identifies the old
        ``CR短剧`` library that the 91crdjai source replaces.
        """
        migration_key = "migration:91crdjai_replace_legacy_cr_drama"
        with self._lock, self._connect() as connection:
            completed = connection.execute(
                "SELECT 1 FROM app_settings WHERE key = ?", (migration_key,)
            ).fetchone()
            if completed:
                return 0
            rows = connection.execute(
                """
                SELECT id, name, root_path, root_paths
                FROM media_sources
                WHERE section = 'drama' AND provider IN ('alist', 'openlist')
                """
            ).fetchall()
        removed = 0
        for row in rows:
            values = " ".join(
                str(row[key] or "") for key in ("name", "root_path", "root_paths")
            ).casefold()
            if "cr短剧" not in values:
                continue
            if self.delete_media_source(str(row["id"])):
                removed += 1
        with self._lock, self._connect() as connection:
            connection.execute(
                "INSERT OR REPLACE INTO app_settings(key, value, updated_at) "
                "VALUES(?, 'done', CURRENT_TIMESTAMP)",
                (migration_key,),
            )
            connection.commit()
        return removed

    def reorder_media_sources(self, order: Sequence[str]) -> int:
        """Apply a dragged order and return how many rows moved.

        The list arrives from one screen that shows every section at once, so
        the position is assigned per section: dragging a library past one from
        another section must not silently move it between the wall tabs.
        Libraries the caller did not mention keep their relative order and
        follow the ones it did.
        """
        wanted = [str(source_id) for source_id in order]
        with self._lock, self._connect() as connection:
            rows = connection.execute(
                "SELECT id, section, sort_order FROM media_sources"
            ).fetchall()
            by_id = {str(row["id"]): row for row in rows}
            positions: dict[str, int] = {}
            updates: list[tuple[int, str]] = []
            seen: set[str] = set()
            for source_id in wanted:
                row = by_id.get(source_id)
                if row is None or source_id in seen:
                    continue
                seen.add(source_id)
                section = str(row["section"])
                index = positions.get(section, 0)
                positions[section] = index + 1
                if int(row["sort_order"] or 0) != index:
                    updates.append((index, source_id))
            for row in rows:
                source_id = str(row["id"])
                if source_id in seen:
                    continue
                section = str(row["section"])
                index = positions.get(section, 0)
                positions[section] = index + 1
                if int(row["sort_order"] or 0) != index:
                    updates.append((index, source_id))
            if updates:
                connection.executemany(
                    "UPDATE media_sources SET sort_order = ?, updated_at = CURRENT_TIMESTAMP WHERE id = ?",
                    updates,
                )
                connection.commit()
        return len(updates)

    def update_source_scan_state(
        self,
        source_id: str,
        *,
        last_success: int | None,
        last_error: str | None,
        directories: int,
    ) -> None:
        with self._lock, self._connect() as connection:
            connection.execute(
                """
                UPDATE media_sources
                SET last_scan_success = ?, last_scan_error = ?, directories = ?,
                    updated_at = CURRENT_TIMESTAMP
                WHERE id = ?
                """,
                (last_success, last_error, max(0, directories), source_id),
            )

    def record_tvbox_category_snapshot(
        self,
        *,
        source_id: str,
        remote_category_id: str,
        name: str,
        upstream_total: int,
        page_count: int,
        item_count: int,
        last_error: str | None,
    ) -> None:
        """Store the latest independent probe/fetch result for one category."""
        with self._lock, self._connect() as connection:
            connection.execute(
                """
                INSERT INTO tvbox_category_snapshots(
                    source_id, remote_category_id, name, upstream_total,
                    page_count, item_count, last_fetched, last_error
                ) VALUES(?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(source_id, remote_category_id) DO UPDATE SET
                    name = excluded.name,
                    upstream_total = excluded.upstream_total,
                    page_count = excluded.page_count,
                    item_count = excluded.item_count,
                    last_fetched = excluded.last_fetched,
                    last_error = excluded.last_error
                """,
                (
                    source_id,
                    remote_category_id,
                    name,
                    max(0, int(upstream_total)),
                    max(0, int(page_count)),
                    max(0, int(item_count)),
                    int(time.time()),
                    last_error,
                ),
            )

    def tvbox_category_snapshots(self, source_id: str) -> list[dict[str, Any]]:
        with self._lock, self._connect() as connection:
            rows = connection.execute(
                """
                SELECT source_id, remote_category_id, name, upstream_total,
                       page_count, item_count, last_fetched, last_error
                FROM tvbox_category_snapshots
                WHERE source_id = ?
                ORDER BY rowid
                """,
                (source_id,),
            ).fetchall()
        return [dict(row) for row in rows]

    def delete_tvbox_category_snapshots_not_in(
        self,
        source_id: str,
        remote_category_ids: Sequence[str],
    ) -> None:
        ids = tuple(str(value) for value in remote_category_ids if str(value))
        with self._lock, self._connect() as connection:
            if ids:
                placeholders = ",".join("?" for _ in ids)
                connection.execute(
                    f"""
                    DELETE FROM tvbox_category_snapshots
                    WHERE source_id = ?
                      AND remote_category_id NOT IN ({placeholders})
                    """,
                    (source_id, *ids),
                )
            else:
                connection.execute(
                    "DELETE FROM tvbox_category_snapshots WHERE source_id = ?",
                    (source_id,),
                )

    @staticmethod
    def _source_record(source: dict[str, Any]) -> dict[str, Any]:
        roots = normalize_root_paths(
            source.get("root_paths"),
            fallback=source.get("root_path") or "/",
        )
        return {
            "id": str(source["id"]),
            "name": str(source["name"]),
            "provider": str(source.get("provider") or "alist"),
            "base_url": str(source["base_url"]).rstrip("/"),
            "root_path": roots[0],
            "root_paths": json.dumps(roots),
            "excluded_paths": json.dumps(
                normalize_excluded_paths(source.get("excluded_paths"), roots=roots),
                ensure_ascii=False,
            ),
            "section": str(source["section"]),
            "scan_mode": str(source.get("scan_mode") or "tree"),
            "anonymous": int(bool(source.get("anonymous", True))),
            "token": str(source.get("token") or ""),
            "username": str(source.get("username") or ""),
            "password": str(source.get("password") or ""),
            "enabled": int(bool(source.get("enabled", True))),
            "parent_source_id": str(source.get("parent_source_id") or "") or None,
            "virtual_category_id": str(source.get("virtual_category_id") or "") or None,
            "virtual_category_name": str(source.get("virtual_category_name") or "") or None,
            "virtual_category_type": str(source.get("virtual_category_type") or "") or None,
            "config_json": source.get("config_json"),
            "latency_ms": (
                int(source["latency_ms"])
                if source.get("latency_ms") is not None
                else None
            ),
            "circuit_state": str(source.get("circuit_state") or "CLOSED"),
            "fail_count": int(source.get("fail_count") or 0),
            "cooldown_until": (
                float(source["cooldown_until"])
                if source.get("cooldown_until") is not None
                else None
            ),
            "quality": str(source.get("quality") or "自动"),
        }

    @staticmethod
    def _normalize_source(row: sqlite3.Row | dict[str, Any]) -> dict[str, Any]:
        source = dict(row)
        source["anonymous"] = bool(source.get("anonymous"))
        source["enabled"] = bool(source.get("enabled"))
        source["root_paths"] = normalize_root_paths(
            source.get("root_paths"),
            fallback=source.get("root_path") or "/",
        )
        source["excluded_paths"] = normalize_excluded_paths(
            source.get("excluded_paths"),
            roots=source["root_paths"],
        )
        if source.get("config_json") is None:
            source["config_json"] = None
        for key in (
            "parent_source_id",
            "virtual_category_id",
            "virtual_category_name",
            "virtual_category_type",
        ):
            if key in source and not source[key]:
                source[key] = None
        source["latency_ms"] = (
            int(source["latency_ms"])
            if source.get("latency_ms") is not None
            else None
        )
        source["circuit_state"] = str(source.get("circuit_state") or "CLOSED")
        source["fail_count"] = int(source.get("fail_count") or 0)
        source["cooldown_until"] = (
            float(source["cooldown_until"])
            if source.get("cooldown_until") is not None
            else None
        )
        source["quality"] = str(source.get("quality") or "自动")
        if "videos" in source:
            source["videos"] = int(source["videos"] or 0)
            source["bytes"] = int(source["bytes"] or 0)
        return source

    def stats(
        self,
        *,
        source: str | None = None,
        sources: Sequence[str] | None = None,
    ) -> dict[str, int]:
        where = "WHERE active = 1"
        params: list[Any] = []
        selected_sources = tuple(sources) if sources is not None else ((source,) if source else ())
        if selected_sources:
            source_clause, source_params = self._sources_clause(selected_sources)
            where += f" AND {source_clause}"
            params.extend(source_params)
        with self._lock, self._connect() as connection:
            row = connection.execute(
                f"SELECT COUNT(*) AS active, COALESCE(SUM(size), 0) AS bytes FROM videos {where}",
                params,
            ).fetchone()
        return {"videos": int(row["active"]), "bytes": int(row["bytes"])}

    def fast_start_candidates(
        self,
        *,
        force: bool = False,
        sources: Sequence[str] = ("guangya",),
    ) -> list[dict[str, Any]]:
        condition = "" if force else "AND fast_start IS NULL"
        source_clause, source_params = self._sources_clause(sources)
        with self._lock, self._connect() as connection:
            rows = connection.execute(
                f"""
                SELECT id, path, name, source
                FROM videos
                WHERE active = 1
                  AND {source_clause}
                  AND (lower(name) LIKE '%.mp4' OR lower(name) LIKE '%.m4v' OR lower(name) LIKE '%.mov')
                  {condition}
                ORDER BY id
                """,
                source_params,
            ).fetchall()
        return [dict(row) for row in rows]

    def update_fast_start(self, video_id: int, status: str, detail: str) -> None:
        with self._lock, self._connect() as connection:
            connection.execute(
                """
                UPDATE videos
                SET fast_start = ?, fast_start_detail = ?, fast_start_checked_at = CURRENT_TIMESTAMP
                WHERE id = ? AND active = 1
                """,
                (status, detail[:240], video_id),
            )

    def fast_start_summary(self, *, sources: Sequence[str] = ("guangya",)) -> dict[str, int]:
        source_clause, source_params = self._sources_clause(sources)
        with self._lock, self._connect() as connection:
            rows = connection.execute(
                f"""
                SELECT fast_start, COUNT(*) AS count
                FROM videos
                WHERE active = 1
                  AND {source_clause}
                  AND (lower(name) LIKE '%.mp4' OR lower(name) LIKE '%.m4v' OR lower(name) LIKE '%.mov')
                GROUP BY fast_start
                """,
                source_params,
            ).fetchall()
        counts = {str(row["fast_start"]): int(row["count"]) for row in rows if row["fast_start"]}
        total = sum(int(row["count"]) for row in rows)
        checked = sum(counts.values())
        return {
            "total": total,
            "checked": checked,
            "optimized": counts.get("optimized", 0),
            "notOptimized": counts.get("not_optimized", 0),
            "inconclusive": counts.get("inconclusive", 0),
            "errors": counts.get("error", 0),
            "pending": total - checked,
        }

    def fast_start_issues(
        self,
        *,
        limit: int,
        sources: Sequence[str] = ("guangya",),
    ) -> list[dict[str, Any]]:
        source_clause, source_params = self._sources_clause(sources)
        with self._lock, self._connect() as connection:
            rows = connection.execute(
                f"""
                SELECT id, name, path, fast_start, fast_start_detail, fast_start_checked_at
                FROM videos
                WHERE active = 1
                  AND {source_clause}
                  AND fast_start IN ('not_optimized', 'inconclusive', 'error')
                ORDER BY CASE fast_start WHEN 'not_optimized' THEN 0 WHEN 'error' THEN 1 ELSE 2 END, id
                LIMIT ?
                """,
                [*source_params, limit],
            ).fetchall()
        return [dict(row) for row in rows]

    def feed(
        self,
        *,
        limit: int,
        cursor: str | None,
        mode: str,
        exclude_ids: set[int] | None = None,
        start_id: int | None = None,
        source: str = "guangya",
        sources: Sequence[str] | None = None,
        category: str | None = None,
        duration_boundary: float = 180.0,
    ) -> tuple[list[dict[str, Any]], str | None, int]:
        excluded = exclude_ids or set()
        selected_sources = tuple(sources) if sources is not None else (source,)
        scope = ",".join(sorted(selected_sources))
        filter_key = self._filter_key(excluded, start_id, f"{scope}:{category or 'all'}")
        seed, offset, cursor_mode, cursor_filter = self._decode_cursor(cursor)
        if cursor and (cursor_mode != mode or cursor_filter != filter_key):
            seed, offset = secrets.randbits(63), 0

        with self._lock, self._connect() as connection:
            source_clause, source_params = self._sources_clause(selected_sources)
            conditions = ["active = 1", source_clause]
            params: list[Any] = list(source_params)
            if category == "short":
                conditions.append("duration_seconds < ?")
                params.append(duration_boundary)
            elif category == "long":
                conditions.append("duration_seconds >= ?")
                params.append(duration_boundary)
            rows = [
                dict(row)
                for row in connection.execute(
                    f"SELECT * FROM videos WHERE {' AND '.join(conditions)} ORDER BY id",
                    params,
                ).fetchall()
            ]

        total = len(rows)
        filtered = [row for row in rows if row["id"] not in excluded or row["id"] == start_id]
        if not filtered:
            filtered = rows

        if mode == "newest":
            filtered.sort(key=lambda row: (row.get("modified") or "", row["id"]), reverse=True)
        elif mode == "oldest":
            filtered.sort(key=lambda row: (row.get("modified") or "", row["id"]))
        else:
            random.Random(seed).shuffle(filtered)

        if start_id is not None:
            for index, row in enumerate(filtered):
                if row["id"] == start_id:
                    filtered.insert(0, filtered.pop(index))
                    break

        page = filtered[offset : offset + limit]
        next_offset = offset + len(page)
        next_cursor = None
        if next_offset < len(filtered):
            next_cursor = self._encode_cursor(seed, next_offset, mode, filter_key)
        return page, next_cursor, total

    @staticmethod
    def _encode_cursor(seed: int, offset: int, mode: str, filter_key: str) -> str:
        payload = json.dumps(
            {"s": seed, "o": offset, "m": mode, "x": filter_key}, separators=(",", ":")
        )
        return base64.urlsafe_b64encode(payload.encode()).decode().rstrip("=")

    @staticmethod
    def _decode_cursor(cursor: str | None) -> tuple[int, int, str, str]:
        if not cursor:
            return secrets.randbits(63), 0, "shuffle", ""
        try:
            padded = cursor + "=" * (-len(cursor) % 4)
            data = json.loads(base64.urlsafe_b64decode(padded).decode())
            return (
                int(data["s"]),
                max(0, int(data["o"])),
                str(data["m"]),
                str(data.get("x") or ""),
            )
        except (ValueError, KeyError, TypeError, json.JSONDecodeError):
            return secrets.randbits(63), 0, "shuffle", ""

    @staticmethod
    def _filter_key(exclude_ids: set[int], start_id: int | None, scope: str = "") -> str:
        value = ",".join(str(video_id) for video_id in sorted(exclude_ids))
        digest = hashlib.blake2s(value.encode(), digest_size=6).hexdigest() if value else ""
        return f"{scope}:{digest}:{start_id or ''}"

    def duration_candidates(
        self,
        *,
        force: bool = False,
        limit: int = 30,
        sources: Sequence[str] = ("guangya",),
    ) -> list[dict[str, Any]]:
        retry_condition = "" if force else (
            "AND (metadata_checked_at IS NULL "
            "OR metadata_checked_at < datetime('now', '-1 day'))"
        )
        source_clause, source_params = self._sources_clause(sources)
        with self._lock, self._connect() as connection:
            rows = connection.execute(
                f"""
                SELECT id, path, name, size, source
                FROM videos
                WHERE active = 1
                  AND {source_clause}
                  AND duration_seconds IS NULL
                  AND (lower(name) LIKE '%.mp4' OR lower(name) LIKE '%.m4v' OR lower(name) LIKE '%.mov')
                  {retry_condition}
                ORDER BY size DESC, id
                LIMIT ?
                """,
                [*source_params, max(1, limit)],
            ).fetchall()
        return [dict(row) for row in rows]

    def update_media_metadata(
        self,
        video_id: int,
        *,
        duration_seconds: float | None = None,
        media_kind: str | None = None,
        detail: str = "browser",
    ) -> None:
        assignments = ["metadata_checked_at = CURRENT_TIMESTAMP", "metadata_detail = ?"]
        params: list[Any] = [detail[:240]]
        if duration_seconds is not None and duration_seconds > 0:
            assignments.append("duration_seconds = ?")
            params.append(float(duration_seconds))
        if media_kind in {"audio", "video"}:
            assignments.append(
                "media_kind = CASE "
                "WHEN LOWER(COALESCE(media_format, '')) = 'm3u8' THEN 'video' "
                "ELSE ? END"
            )
            params.append(media_kind)
        params.append(video_id)
        with self._lock, self._connect() as connection:
            connection.execute(
                f"UPDATE videos SET {', '.join(assignments)} WHERE id = ? AND active = 1",
                params,
            )

    def asmr_authors(
        self,
        *,
        search: str = "",
        limit: int | None = None,
        offset: int = 0,
        sources: Sequence[str] = ("asmr",),
    ) -> list[dict[str, Any]]:
        selected = tuple(dict.fromkeys(str(source) for source in sources if source))
        if not selected:
            return []
        placeholders = ", ".join("?" for _ in selected)
        conditions: list[str] = []
        params: list[Any] = [*selected, *selected]
        if search:
            conditions.append("a.author LIKE ? ESCAPE '\\'")
            params.append(f"%{self._escape_like(search)}%")
        # An author folder without active media is not browseable: the author
        # page behind it would answer 0/0/0. Author folders and the media rows
        # under them are written by separate scan steps, so an interrupted scan
        # leaves folders behind - list what actually has media instead.
        with self._lock, self._connect() as connection:
            pagination = ""
            query_params = list(params)
            if limit is not None:
                pagination = " LIMIT ? OFFSET ?"
                query_params.extend([limit, offset])
            rows = connection.execute(
                f"""
                SELECT a.author,
                       COUNT(v.id) AS item_count,
                       SUM(CASE
                           WHEN LOWER(COALESCE(v.media_format, '')) = 'm3u8'
                                OR v.media_kind = 'video' THEN 1 ELSE 0
                       END) AS video_count,
                       SUM(CASE
                           WHEN LOWER(COALESCE(v.media_format, '')) != 'm3u8'
                                AND v.media_kind = 'audio' THEN 1 ELSE 0
                       END) AS audio_count,
                       MAX(v.modified) AS modified
                FROM (
                    SELECT DISTINCT author FROM asmr_author_directories
                    WHERE source IN ({placeholders})
                ) a
                LEFT JOIN videos v ON v.author = a.author AND v.active = 1
                    AND v.source IN ({placeholders})
                {f"WHERE {' AND '.join(conditions)}" if conditions else ""}
                GROUP BY a.author
                HAVING COUNT(v.id) > 0
                ORDER BY a.author COLLATE NOCASE{pagination}
                """,
                query_params,
            ).fetchall()
        return [dict(row) for row in rows]

    def asmr_author_count(
        self,
        *,
        search: str = "",
        sources: Sequence[str] = ("asmr",),
    ) -> int:
        selected = tuple(dict.fromkeys(str(source) for source in sources if source))
        if not selected:
            return 0
        placeholders = ", ".join("?" for _ in selected)
        conditions: list[str] = []
        params: list[Any] = list(selected)
        if search:
            conditions.append("author LIKE ? ESCAPE '\\'")
            params.append(f"%{self._escape_like(search)}%")
        with self._lock, self._connect() as connection:
            row = connection.execute(
                f"""
                SELECT COUNT(*) FROM (
                    SELECT d.author
                    FROM asmr_author_directories d
                    WHERE d.source IN ({placeholders})
                    {f"AND {' AND '.join(conditions)}" if conditions else ""}
                    GROUP BY d.author
                    HAVING EXISTS (
                        SELECT 1 FROM videos v
                        WHERE v.author = d.author AND v.active = 1
                            AND v.source IN ({placeholders})
                    )
                )
                """,
                [*params, *selected],
            ).fetchone()
        return int(row[0] or 0)

    def asmr_author_for_path(self, *, source: str, path: str) -> str | None:
        with self._lock, self._connect() as connection:
            row = connection.execute(
                """
                SELECT author FROM asmr_author_directories
                WHERE source = ? AND (path = ? OR ? LIKE path || '/%')
                ORDER BY LENGTH(path) DESC LIMIT 1
                """,
                (source, path, path),
            ).fetchone()
        return str(row["author"]) if row else None

    def asmr_author_exists(self, *, author: str, sources: Sequence[str]) -> bool:
        source_clause, source_params = self._sources_clause(sources)
        with self._lock, self._connect() as connection:
            row = connection.execute(
                f"""
                SELECT 1 FROM asmr_author_directories
                WHERE {source_clause} AND author = ? LIMIT 1
                """,
                [*source_params, author],
            ).fetchone()
        return row is not None

    def asmr_items(
        self,
        *,
        author: str,
        kind: str = "all",
        search: str = "",
        limit: int | None = None,
        offset: int = 0,
        sources: Sequence[str] = ("asmr",),
    ) -> list[dict[str, Any]]:
        source_clause, source_params = self._sources_clause(sources)
        conditions = [
            "active = 1",
            source_clause,
            "author = ?",
            "EXISTS (SELECT 1 FROM asmr_author_directories d "
            "WHERE d.source = videos.source AND d.author = videos.author)",
        ]
        params: list[Any] = [*source_params, author]
        if kind == "video":
            conditions.append(
                "(LOWER(COALESCE(media_format, '')) = 'm3u8' OR media_kind = 'video')"
            )
        elif kind == "audio":
            conditions.append(
                "LOWER(COALESCE(media_format, '')) != 'm3u8' AND media_kind = 'audio'"
            )
        if search:
            conditions.append("name LIKE ? ESCAPE '\\'")
            params.append(f"%{self._escape_like(search)}%")
        with self._lock, self._connect() as connection:
            pagination = ""
            query_params = list(params)
            if limit is not None:
                pagination = " LIMIT ? OFFSET ?"
                query_params.extend([limit, offset])
            rows = connection.execute(
                f"""
                SELECT *
                FROM videos
                WHERE {' AND '.join(conditions)}
                ORDER BY name COLLATE NOCASE, id{pagination}
                """,
                query_params,
            ).fetchall()
        return [dict(row) for row in rows]

    def asmr_item_count(
        self,
        *,
        author: str,
        kind: str = "all",
        search: str = "",
        sources: Sequence[str] = ("asmr",),
    ) -> int:
        source_clause, source_params = self._sources_clause(sources)
        conditions = ["active = 1", source_clause, "author = ?"]
        params: list[Any] = [*source_params, author]
        if kind == "video":
            conditions.append(
                "(LOWER(COALESCE(media_format, '')) = 'm3u8' OR media_kind = 'video')"
            )
        elif kind == "audio":
            conditions.append(
                "LOWER(COALESCE(media_format, '')) != 'm3u8' AND media_kind = 'audio'"
            )
        if search:
            conditions.append("name LIKE ? ESCAPE '\\'")
            params.append(f"%{self._escape_like(search)}%")
        with self._lock, self._connect() as connection:
            row = connection.execute(
                f"SELECT COUNT(*) FROM videos WHERE {' AND '.join(conditions)}",
                params,
            ).fetchone()
        return int(row[0] or 0)

    def update_source_health(
        self,
        source_id: str,
        *,
        latency_ms: int | None = None,
        circuit_state: str | None = None,
        fail_count: int | None = None,
        cooldown_until: float | None = ...,  # type: ignore[assignment]
    ) -> dict[str, Any] | None:
        """Persist latency and circuit-breaker state without touching sort order."""
        fields: list[str] = []
        params: list[Any] = []
        if latency_ms is not None:
            fields.append("latency_ms = ?")
            params.append(max(0, int(latency_ms)))
        if circuit_state is not None:
            fields.append("circuit_state = ?")
            params.append(str(circuit_state))
        if fail_count is not None:
            fields.append("fail_count = ?")
            params.append(max(0, int(fail_count)))
        if cooldown_until is not ...:
            fields.append("cooldown_until = ?")
            params.append(float(cooldown_until) if cooldown_until is not None else None)
        if not fields:
            return self.get_media_source(source_id)
        params.append(source_id)
        with self._lock, self._connect() as connection:
            connection.execute(
                f"UPDATE media_sources SET {', '.join(fields)} WHERE id = ?",
                params,
            )
            connection.commit()
        return self.get_media_source(source_id)

    def list_v1_favorites(self) -> list[dict[str, Any]]:
        with self._lock, self._connect() as connection:
            rows = connection.execute(
                """
                SELECT item_id, title, poster_url, category, year, rating,
                       quality_tag, meta_json, created_at
                FROM favorites
                ORDER BY created_at DESC, item_id ASC
                """
            ).fetchall()
        items: list[dict[str, Any]] = []
        for row in rows:
            entry = dict(row)
            try:
                entry["meta"] = json.loads(str(entry.pop("meta_json") or "{}"))
            except ValueError:
                entry["meta"] = {}
            items.append(entry)
        return items

    def v1_favorite_ids(self) -> set[str]:
        with self._lock, self._connect() as connection:
            rows = connection.execute("SELECT item_id FROM favorites").fetchall()
        return {str(row["item_id"]) for row in rows}

    def upsert_v1_favorite(self, item: dict[str, Any]) -> dict[str, Any]:
        now = int(time.time())
        meta = item.get("meta") if isinstance(item.get("meta"), dict) else {}
        record = {
            "item_id": str(item["item_id"]),
            "title": str(item.get("title") or item["item_id"]),
            "poster_url": str(item.get("poster_url") or ""),
            "category": str(item.get("category") or "电影"),
            "year": int(item["year"]) if item.get("year") else None,
            "rating": float(item.get("rating") or 0.0),
            "quality_tag": str(item.get("quality_tag") or ""),
            "meta_json": json.dumps(meta, ensure_ascii=False),
            "created_at": now,
        }
        with self._lock, self._connect() as connection:
            connection.execute(
                """
                INSERT INTO favorites(
                    item_id, title, poster_url, category, year, rating,
                    quality_tag, meta_json, created_at
                )
                VALUES(
                    :item_id, :title, :poster_url, :category, :year, :rating,
                    :quality_tag, :meta_json, :created_at
                )
                ON CONFLICT(item_id) DO UPDATE SET
                    title = excluded.title,
                    poster_url = CASE
                        WHEN excluded.poster_url != '' THEN excluded.poster_url
                        ELSE favorites.poster_url
                    END,
                    category = excluded.category,
                    year = COALESCE(excluded.year, favorites.year),
                    rating = CASE WHEN excluded.rating > 0 THEN excluded.rating ELSE favorites.rating END,
                    quality_tag = CASE
                        WHEN excluded.quality_tag != '' THEN excluded.quality_tag
                        ELSE favorites.quality_tag
                    END,
                    meta_json = excluded.meta_json
                """,
                record,
            )
            connection.commit()
        return {**record, "meta": meta}

    def delete_v1_favorite(self, item_id: str) -> bool:
        with self._lock, self._connect() as connection:
            cursor = connection.execute(
                "DELETE FROM favorites WHERE item_id = ?",
                (str(item_id),),
            )
            connection.commit()
        return cursor.rowcount > 0

    def list_v1_history(self, limit: int = 100) -> list[dict[str, Any]]:
        bounded = max(1, min(int(limit), 500))
        with self._lock, self._connect() as connection:
            rows = connection.execute(
                """
                SELECT item_id, title, poster_url, category, episode,
                       episodes_count, position_sec, duration_sec, route_id,
                       meta_json, updated_at
                FROM watch_history
                ORDER BY updated_at DESC, item_id ASC
                LIMIT ?
                """,
                (bounded,),
            ).fetchall()
        items: list[dict[str, Any]] = []
        for row in rows:
            entry = dict(row)
            try:
                entry["meta"] = json.loads(str(entry.pop("meta_json") or "{}"))
            except ValueError:
                entry["meta"] = {}
            items.append(entry)
        return items

    def upsert_v1_history(self, entry: dict[str, Any]) -> dict[str, Any]:
        now = int(time.time())
        meta = entry.get("meta") if isinstance(entry.get("meta"), dict) else {}
        record = {
            "item_id": str(entry["item_id"]),
            "title": str(entry.get("title") or entry["item_id"]),
            "poster_url": str(entry.get("poster_url") or ""),
            "category": str(entry.get("category") or "电影"),
            "episode": max(1, int(entry.get("episode") or 1)),
            "episodes_count": max(1, int(entry.get("episodes_count") or 1)),
            "position_sec": max(0.0, float(entry.get("position_sec") or 0.0)),
            "duration_sec": max(0.0, float(entry.get("duration_sec") or 0.0)),
            "route_id": str(entry["route_id"]) if entry.get("route_id") else None,
            "meta_json": json.dumps(meta, ensure_ascii=False),
            "updated_at": now,
        }
        with self._lock, self._connect() as connection:
            connection.execute(
                """
                INSERT INTO watch_history(
                    item_id, title, poster_url, category, episode,
                    episodes_count, position_sec, duration_sec, route_id,
                    meta_json, updated_at
                )
                VALUES(
                    :item_id, :title, :poster_url, :category, :episode,
                    :episodes_count, :position_sec, :duration_sec, :route_id,
                    :meta_json, :updated_at
                )
                ON CONFLICT(item_id) DO UPDATE SET
                    title = excluded.title,
                    poster_url = CASE
                        WHEN excluded.poster_url != '' THEN excluded.poster_url
                        ELSE watch_history.poster_url
                    END,
                    category = excluded.category,
                    episode = excluded.episode,
                    episodes_count = MAX(1, excluded.episodes_count),
                    position_sec = excluded.position_sec,
                    duration_sec = CASE
                        WHEN excluded.duration_sec > 0 THEN excluded.duration_sec
                        ELSE watch_history.duration_sec
                    END,
                    route_id = COALESCE(excluded.route_id, watch_history.route_id),
                    meta_json = excluded.meta_json,
                    updated_at = excluded.updated_at
                """,
                record,
            )
            connection.commit()
        return {**record, "meta": meta}

    def delete_v1_history(self, item_id: str) -> bool:
        with self._lock, self._connect() as connection:
            cursor = connection.execute(
                "DELETE FROM watch_history WHERE item_id = ?",
                (str(item_id),),
            )
            connection.commit()
        return cursor.rowcount > 0

    def clear_v1_history(self) -> int:
        with self._lock, self._connect() as connection:
            cursor = connection.execute("DELETE FROM watch_history")
            connection.commit()
        return int(cursor.rowcount)

    def list_indexed_media_for_aggregation(
        self,
        *,
        sources: Sequence[str],
        query: str | None = None,
        limit: int = 300,
    ) -> list[dict[str, Any]]:
        """Read movies, dramas and standalone videos across enabled sources for dual-track aggregation."""
        if not sources:
            return []
        per_bucket_limit = max(20, min(int(limit), 1000))
        source_clause, source_params = self._sources_clause(sources)
        like_term = f"%{self._escape_like(query.strip())}%" if query and query.strip() else None

        movie_source_clause = source_clause.replace("source IN", "m.source IN")
        movie_where = f"v.active = 1 AND v.hidden = 0 AND {movie_source_clause}"
        movie_params: list[Any] = list(source_params)
        if like_term:
            movie_where += (
                " AND (m.display_title LIKE ? ESCAPE '\\' "
                "OR COALESCE(m.original_title, '') LIKE ? ESCAPE '\\' "
                "OR v.name LIKE ? ESCAPE '\\')"
            )
            movie_params.extend([like_term, like_term, like_term])

        drama_source_clause = source_clause.replace("source IN", "d.source IN")
        drama_where = f"d.episode_count > 0 AND {drama_source_clause}"
        drama_params: list[Any] = list(source_params)
        if like_term:
            drama_where += " AND (d.title LIKE ? ESCAPE '\\' OR COALESCE(d.tags, '') LIKE ? ESCAPE '\\')"
            drama_params.extend([like_term, like_term])

        video_source_clause = source_clause.replace("source IN", "v.source IN")
        video_where = (
            f"v.active = 1 AND v.hidden = 0 AND v.series_id IS NULL "
            f"AND COALESCE(v.author, '') = '' AND {video_source_clause} "
            f"AND NOT EXISTS (SELECT 1 FROM movies m WHERE m.video_id = v.id)"
        )
        video_params: list[Any] = list(source_params)
        if like_term:
            video_where += " AND (COALESCE(v.display_title, '') LIKE ? ESCAPE '\\' OR v.name LIKE ? ESCAPE '\\')"
            video_params.extend([like_term, like_term])

        results: list[dict[str, Any]] = []
        with self._lock, self._connect() as connection:
            movie_rows = connection.execute(
                f"""
                SELECT m.id AS entity_id, m.video_id, m.source, m.display_title AS title,
                       m.original_title, m.year, m.overview, m.poster_url, m.backdrop_url,
                       m.rating, m.runtime_minutes, m.release_date,
                       v.path, v.name, v.modified, v.thumb, v.duration_seconds, v.media_format
                FROM movies m
                JOIN videos v ON v.id = m.video_id
                WHERE {movie_where}
                ORDER BY (COALESCE(m.poster_url, '') != '') DESC, m.id DESC
                LIMIT ?
                """,
                [*movie_params, per_bucket_limit],
            ).fetchall()
            for row in movie_rows:
                item = dict(row)
                item["kind"] = "movie"
                item["episode_count"] = 1
                results.append(item)

            drama_rows = connection.execute(
                f"""
                SELECT d.id AS entity_id, d.source, d.title, d.category, d.poster_url,
                       d.overview, d.tags, d.episode_count, d.folder, d.updated_at AS modified
                FROM dramas d
                WHERE {drama_where}
                ORDER BY d.updated_at DESC, d.id DESC
                LIMIT ?
                """,
                [*drama_params, per_bucket_limit],
            ).fetchall()
            for row in drama_rows:
                item = dict(row)
                item["kind"] = "drama"
                results.append(item)

            video_rows = connection.execute(
                f"""
                SELECT v.id AS video_id, v.source,
                       COALESCE(NULLIF(TRIM(v.display_title), ''), v.name) AS title,
                       v.original_title, v.year, v.poster_url, v.backdrop_url,
                       v.path, v.name, v.modified, v.thumb, v.duration_seconds, v.media_format
                FROM videos v
                WHERE {video_where}
                ORDER BY v.id DESC
                LIMIT ?
                """,
                [*video_params, per_bucket_limit],
            ).fetchall()
            for row in video_rows:
                item = dict(row)
                item["kind"] = "video"
                item["entity_id"] = str(item["video_id"])
                item["episode_count"] = 1
                results.append(item)
        return results

    @staticmethod
    def _sources_clause(sources: Sequence[str]) -> tuple[str, list[str]]:
        selected = tuple(dict.fromkeys(str(source) for source in sources if source))
        if not selected:
            return "0 = 1", []
        placeholders = ", ".join("?" for _ in selected)
        return f"source IN ({placeholders})", list(selected)

    @staticmethod
    def _escape_like(value: str) -> str:
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
