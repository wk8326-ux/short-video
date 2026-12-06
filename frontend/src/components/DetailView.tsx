import { useEffect, useState } from "react";
import type { MediaDetail, MediaRoute, WatchHistoryRecord } from "../types/media";
import { BackIcon, BookmarkIcon, ChevronDownIcon, PlaySolidIcon } from "./Icons";
import { formatDuration } from "../utils/format";
import { PosterArtwork } from "./PosterArtwork";

type Props = {
  open: boolean;
  loading: boolean;
  detail: MediaDetail | null;
  error: string;
  activeRoute: MediaRoute | null;
  isFavorite: boolean;
  historyRecord: WatchHistoryRecord | undefined;
  onClose: () => void;
  onPlay: (episode: number, startSec: number) => void;
  onToggleFavorite: () => void;
  onOpenRoutes: () => void;
  onRetry: () => void;
};

export function DetailView({
  open,
  loading,
  detail,
  error,
  activeRoute,
  isFavorite,
  historyRecord,
  onClose,
  onPlay,
  onToggleFavorite,
  onOpenRoutes,
  onRetry,
}: Props) {
  const [epDesc, setEpDesc] = useState(false);
  const [epPage, setEpPage] = useState(0);
  const [synopsisExpanded, setSynopsisExpanded] = useState(false);

  useEffect(() => {
    setEpDesc(false);
    setEpPage(0);
    setSynopsisExpanded(false);
  }, [detail?.id]);

  if (!open) return null;

  const episodes = activeRoute?.episodes || [];
  const orderedEps = epDesc ? [...episodes].reverse() : episodes;
  const pageSize = 50;
  const pages = Math.max(1, Math.ceil(orderedEps.length / pageSize));
  const safePage = Math.min(epPage, pages - 1);
  const slice = orderedEps.slice(safePage * pageSize, (safePage + 1) * pageSize);

  const isLongRow =
    detail?.category === "纪录片" || detail?.category === "综艺";
  const targetEp = historyRecord?.episode ?? 1;
  const targetPos = historyRecord?.position_sec ?? 0;

  return (
    <div className="subview subview-detail" role="dialog" aria-modal="true" aria-label="影视详情">
      <header className="topbar">
        <button type="button" className="icon-btn" aria-label="返回" onClick={onClose}>
          <BackIcon />
        </button>
        <span className="topbar-title-truncate">{detail?.title || "详情"}</span>
      </header>

      {error ? (
        <div className="empty-state">
          <div>详情加载失败</div>
          <p>{error}</p>
          <button type="button" className="btn-secondary" onClick={onRetry}>
            重试
          </button>
        </div>
      ) : loading || !detail ? (
        <div className="detail-wrap">
          <div className="detail-still skeleton-box" />
          <div className="skeleton-box skeleton-title-bar" />
        </div>
      ) : (
        <div className="detail-wrap">
          <div className="detail-still">
            <PosterArtwork item={detail} widescreen widthHint={1080} />
          </div>

          <div>
            <h1 className="detail-title">{detail.title}</h1>
            <div className="detail-meta tnum">
              <span className="detail-rating">{detail.rating.toFixed(1)} 分</span>
              <span>{detail.year}</span>
              <span>{detail.region}</span>
              <span>{detail.category}</span>
            </div>
          </div>

          <div className="detail-inline-bar">
            <button
              type="button"
              className="btn-primary detail-play-btn"
              disabled={!activeRoute}
              onClick={() => onPlay(targetEp, targetPos)}
            >
              <PlaySolidIcon />
              <span>{historyRecord ? "续播" : "播放"}</span>
            </button>
            <button
              type="button"
              className={`fav-btn${isFavorite ? " active" : ""}`}
              title={isFavorite ? "取消收藏" : "加入收藏"}
              aria-label={isFavorite ? "取消收藏" : "加入收藏"}
              onClick={onToggleFavorite}
            >
              <BookmarkIcon className="ico ico-sm" />
            </button>
            <button
              type="button"
              className="inline-route-btn"
              aria-label="切换播放线路"
              onClick={onOpenRoutes}
            >
              <span className="inline-route-left">
                <span
                  className={`dot ${
                    !activeRoute
                      ? "off"
                      : activeRoute.circuit === "OPEN"
                        ? "err"
                        : activeRoute.latency > 90
                          ? "warn"
                          : ""
                  }`}
                />
                <span className="inline-route-name">
                  {activeRoute ? activeRoute.name : "无可用线路"}
                </span>
              </span>
              <span className="inline-route-right tnum">
                {activeRoute ? `${activeRoute.latency}ms` : ""}
                <ChevronDownIcon />
              </span>
            </button>
          </div>

          {episodes.length > 1 && (
            <div>
              <div className="sec-head">
                <span className="sec-title">
                  选集 <span className="topbar-count tnum">({episodes.length})</span>
                </span>
                <button
                  type="button"
                  className="btn-ghost"
                  onClick={() => setEpDesc((prev) => !prev)}
                >
                  {epDesc ? "倒序 ↓" : "正序 ↑"}
                </button>
              </div>
              {pages > 1 && (
                <div className="chip-group chip-group-mb">
                  {Array.from({ length: pages }, (_, i) => (
                    <button
                      key={i}
                      type="button"
                      className={`chip${i === safePage ? " active" : ""}`}
                      onClick={() => setEpPage(i)}
                    >
                      {i * pageSize + 1}-{Math.min(orderedEps.length, (i + 1) * pageSize)}
                    </button>
                  ))}
                </div>
              )}
              {isLongRow ? (
                <div>
                  {slice.map((ep) => (
                    <button
                      key={ep.episode_id}
                      type="button"
                      className={`ep-long-row${historyRecord?.episode === ep.num ? " active" : ""}`}
                      onClick={() => onPlay(ep.num, 0)}
                    >
                      <div className="ep-long-thumb">
                        <PosterArtwork item={detail} widescreen widthHint={360} />
                      </div>
                      <div className="row-info">
                        <div className="row-title">
                          {ep.name} · {ep.title}
                        </div>
                        <div className="row-sub tnum">{formatDuration(ep.duration)}</div>
                      </div>
                    </button>
                  ))}
                </div>
              ) : (
                <div className="ep-grid-5">
                  {slice.map((ep) => (
                    <button
                      key={ep.episode_id}
                      type="button"
                      className={`ep-cell tnum${historyRecord?.episode === ep.num ? " active" : ""}`}
                      onClick={() => onPlay(ep.num, 0)}
                    >
                      {ep.num}
                    </button>
                  ))}
                </div>
              )}
            </div>
          )}

          <div>
            <div className="sec-head">
              <span className="sec-title">简介</span>
              {detail.director && <span className="sec-sub">{detail.director}</span>}
            </div>
            <p className={`synopsis${synopsisExpanded ? "" : " clamped"}`}>
              {detail.synopsis || "暂无剧情简介。"}
            </p>
            <button
              type="button"
              className="btn-ghost btn-ghost-accent"
              onClick={() => setSynopsisExpanded((prev) => !prev)}
            >
              {synopsisExpanded ? "收起" : "展开"}
            </button>
          </div>
        </div>
      )}
    </div>
  );
}
