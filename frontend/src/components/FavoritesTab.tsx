import type { FavoriteRecord, MediaItem } from "../types/media";
import { BookmarkIcon } from "./Icons";
import { PosterCard } from "./PosterCard";

type Props = {
  favorites: FavoriteRecord[];
  onOpenDetail: (item: MediaItem) => void;
  onGoCatalog: () => void;
};

function favoriteToMediaItem(fav: FavoriteRecord): MediaItem {
  const meta = fav.meta || {};
  return {
    id: fav.item_id,
    title: fav.title,
    en: meta.en || "",
    category: fav.category || meta.category || "电影",
    year: fav.year || meta.year || 2024,
    rating: fav.rating || meta.rating || 8.0,
    hot: meta.hot || 80,
    region: meta.region || "综合",
    quality_tag: fav.quality_tag || meta.quality_tag || "1080P",
    episodes_count: meta.episodes_count || 1,
    duration: meta.duration || 5400,
    tags: meta.tags || [],
    poster_url: fav.poster_url || meta.poster_url || "",
    backdrop_url: meta.backdrop_url || fav.poster_url || "",
    palette: meta.palette || ["#0E1726", "#1E3250", "#3B82F6"],
    source_badges: meta.source_badges || [],
    routes_count: meta.routes_count || 1,
  };
}

export function FavoritesTab({ favorites, onOpenDetail, onGoCatalog }: Props) {
  return (
    <section aria-label="我的收藏">
      <header className="topbar">
        <span className="topbar-title">
          收藏<span className="topbar-count tnum">{favorites.length}</span>
        </span>
      </header>
      <div className="page-body">
        {favorites.length === 0 ? (
          <div className="empty-state">
            <BookmarkIcon />
            <div>暂无收藏</div>
            <p>在详情页或播放时点击收藏图标，会实时同步到云端数据库。</p>
            <button type="button" className="btn-secondary" onClick={onGoCatalog}>
              浏览
            </button>
          </div>
        ) : (
          <div className="poster-grid">
            {favorites.map((fav) => (
              <PosterCard
                key={fav.item_id}
                item={favoriteToMediaItem(fav)}
                onOpenDetail={onOpenDetail}
              />
            ))}
          </div>
        )}
      </div>
    </section>
  );
}
