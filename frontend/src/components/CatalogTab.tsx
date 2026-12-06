import type {
  MediaItem,
  QualityFilter,
  SortMode,
  WatchHistoryRecord,
} from "../types/media";
import { HeroCarousel } from "./HeroCarousel";
import { AlertIcon, FilterIcon, PlusIcon } from "./Icons";
import { PosterArtwork } from "./PosterArtwork";
import { PosterCard } from "./PosterCard";

type Props = {
  categories: string[];
  category: string;
  sort: SortMode;
  qualityFilter: QualityFilter;
  hero: MediaItem[];
  items: MediaItem[];
  history: WatchHistoryRecord[];
  loading: boolean;
  error: string;
  onSelectCategory: (cat: string) => void;
  onOpenSortFilter: () => void;
  onOpenHistory: () => void;
  onOpenDetail: (item: MediaItem) => void;
  onResumeHistory: (record: WatchHistoryRecord) => void;
  onRetry: () => void;
  onGoSettings: () => void;
};

function historyToArtworkItem(h: WatchHistoryRecord): MediaItem {
  const meta = h.meta || {};
  return {
    id: h.item_id,
    title: h.title,
    en: meta.en || "",
    category: h.category || "电影",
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

export function CatalogTab({
  categories,
  category,
  sort,
  qualityFilter,
  hero,
  items,
  history,
  loading,
  error,
  onSelectCategory,
  onOpenSortFilter,
  onOpenHistory,
  onOpenDetail,
  onResumeHistory,
  onRetry,
  onGoSettings,
}: Props) {
  const hasCustomFilter = sort !== "hot" || qualityFilter !== "全部";

  return (
    <section aria-label="影视片库">
      <div className="page-body">
        <HeroCarousel items={hero} onOpenDetail={onOpenDetail} />

        {history.length > 0 && (
          <div>
            <div className="sec-head">
              <span className="sec-title">继续观看</span>
              <button type="button" className="sec-link" onClick={onOpenHistory}>
                历史 ›
              </button>
            </div>
            <div className="cw-rail">
              {history.map((h) => {
                const dur = Math.max(1, h.duration_sec || 3600);
                const pct = Math.min(100, Math.round((h.position_sec / dur) * 100));
                const remMin = Math.max(1, Math.ceil((dur - h.position_sec) / 60));
                const epStr = h.episodes_count > 1 ? `第 ${h.episode} 集` : "";
                return (
                  <button
                    key={h.item_id}
                    type="button"
                    className="cw-card"
                    onClick={() => onResumeHistory(h)}
                  >
                    <div className="cw-thumb">
                      <PosterArtwork item={historyToArtworkItem(h)} widescreen widthHint={360} />
                      <span className="cw-rem tnum">剩余 {remMin} 分钟</span>
                      <div className="cw-prog-track">
                        <div className="cw-prog-fill" style={{ width: `${pct}%` }} />
                      </div>
                    </div>
                    <div className="cw-title">
                      {h.title} {epStr}
                    </div>
                  </button>
                );
              })}
            </div>
          </div>
        )}

        <div className="filter-row">
          <div className="chip-group" role="tablist" aria-label="影视分类">
            {categories.map((c) => (
              <button
                key={c}
                type="button"
                className={`chip${category === c ? " active" : ""}`}
                role="tab"
                aria-selected={category === c}
                onClick={() => onSelectCategory(c)}
              >
                {c}
              </button>
            ))}
          </div>
          <button
            type="button"
            className="icon-btn"
            title="排序与筛选"
            aria-label="排序与筛选"
            onClick={onOpenSortFilter}
          >
            <FilterIcon />
            {hasCustomFilter && <span className="icon-dot" />}
          </button>
        </div>

        {error ? (
          <div className="empty-state">
            <AlertIcon />
            <div>片库加载失败</div>
            <p>{error}</p>
            <button type="button" className="btn-secondary" onClick={onRetry}>
              重试
            </button>
          </div>
        ) : loading && items.length === 0 ? (
          <div className="poster-grid">
            {Array.from({ length: 6 }, (_, i) => (
              <div key={i} className="poster-card skeleton-card-inert">
                <div className="poster-frame skeleton-box" />
                <div className="skeleton-box skeleton-title-bar" />
              </div>
            ))}
          </div>
        ) : items.length === 0 ? (
          <div className="empty-state">
            <PlusIcon className="ico" />
            <div>暂无可浏览片源</div>
            <p>请在「设置」中添加 AList 盘或 TVBox 订阅源，或使用顶部搜索实时检索。</p>
            <button type="button" className="btn-secondary" onClick={onGoSettings}>
              去配置资源源
            </button>
          </div>
        ) : (
          <div className="poster-grid">
            {items.map((item) => (
              <PosterCard key={item.id} item={item} onOpenDetail={onOpenDetail} />
            ))}
          </div>
        )}
      </div>
    </section>
  );
}
