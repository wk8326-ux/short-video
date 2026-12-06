import type { MediaItem, WatchHistoryRecord } from "../types/media";
import { BackIcon, ClockIcon, CloseIcon, PlaySolidIcon, TrashIcon } from "./Icons";
import { formatDuration, formatRelativeTime } from "../utils/format";
import { PosterArtwork } from "./PosterArtwork";

type Props = {
  open: boolean;
  history: WatchHistoryRecord[];
  onClose: () => void;
  onPlayHistory: (record: WatchHistoryRecord) => void;
  onOpenDetail: (item: MediaItem) => void;
  onDeleteItem: (itemId: string) => void;
  onClearAll: () => void;
};

function historyToMediaItem(h: WatchHistoryRecord): MediaItem {
  const meta = h.meta || {};
  return {
    id: h.item_id,
    title: h.title,
    en: meta.en || "",
    category: h.category || meta.category || "电影",
    year: meta.year || 2024,
    rating: meta.rating || 8.0,
    hot: meta.hot || 80,
    region: meta.region || "综合",
    quality_tag: meta.quality_tag || "1080P",
    episodes_count: h.episodes_count || 1,
    duration: h.duration_sec || 3600,
    tags: meta.tags || [],
    poster_url: h.poster_url || meta.poster_url || "",
    backdrop_url: meta.backdrop_url || h.poster_url || "",
    palette: meta.palette || ["#0E1726", "#1E3250", "#3B82F6"],
    source_badges: meta.source_badges || [],
    routes_count: meta.routes_count || 1,
  };
}

export function HistoryView({
  open,
  history,
  onClose,
  onPlayHistory,
  onOpenDetail,
  onDeleteItem,
  onClearAll,
}: Props) {
  if (!open) return null;

  return (
    <div className="subview subview-history" role="dialog" aria-modal="true" aria-label="观看历史">
      <header className="topbar">
        <button type="button" className="icon-btn" aria-label="返回" onClick={onClose}>
          <BackIcon />
        </button>
        <span className="topbar-title">
          历史<span className="topbar-count tnum">{history.length}</span>
        </span>
        {history.length > 0 && (
          <div className="topbar-right">
            <button
              type="button"
              className="icon-btn danger"
              title="清空历史"
              aria-label="清空历史"
              onClick={onClearAll}
            >
              <TrashIcon />
            </button>
          </div>
        )}
      </header>

      <div className="page-body">
        {history.length === 0 ? (
          <div className="empty-state">
            <ClockIcon />
            <div>暂无观看历史</div>
            <p>开始播放任意影片后，进度与集数会自动记录在这里。</p>
          </div>
        ) : (
          <div className="flat-list">
            {history.map((h) => {
              const dur = Math.max(1, h.duration_sec || 3600);
              const pct = Math.min(100, Math.round((h.position_sec / dur) * 100));
              const epStr = h.episodes_count > 1 ? `第 ${h.episode} 集` : "正片";
              const item = historyToMediaItem(h);
              return (
                <div key={h.item_id} className="flat-row">
                  <div
                    className="cw-thumb cw-thumb-sm"
                    onClick={() => onPlayHistory(h)}
                    role="button"
                    tabIndex={0}
                    onKeyDown={(e) => {
                      if (e.key === "Enter") onPlayHistory(h);
                    }}
                  >
                    <PosterArtwork item={item} widescreen widthHint={360} />
                    <div className="cw-prog-track">
                      <div className="cw-prog-fill" style={{ width: `${pct}%` }} />
                    </div>
                  </div>

                  <div className="row-info">
                    <div
                      className="row-title row-title-link"
                      onClick={() => onOpenDetail(item)}
                      role="button"
                      tabIndex={0}
                      onKeyDown={(e) => {
                        if (e.key === "Enter") onOpenDetail(item);
                      }}
                    >
                      {h.title}
                    </div>
                    <div className="row-sub tnum">
                      <span>
                        {epStr} · {formatDuration(h.position_sec)}
                      </span>
                      <span>{pct}%</span>
                      <span className="sec-sub">{formatRelativeTime(h.updated_at)}</span>
                    </div>
                  </div>

                  <div className="row-actions">
                    <button
                      type="button"
                      className="icon-btn accent"
                      title="续播"
                      aria-label="续播"
                      onClick={() => onPlayHistory(h)}
                    >
                      <PlaySolidIcon />
                    </button>
                    <button
                      type="button"
                      className="icon-btn"
                      title="删除"
                      aria-label="删除历史"
                      onClick={() => onDeleteItem(h.item_id)}
                    >
                      <CloseIcon />
                    </button>
                  </div>
                </div>
              );
            })}
          </div>
        )}
      </div>
    </div>
  );
}
