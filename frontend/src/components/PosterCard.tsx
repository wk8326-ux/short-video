import type { MediaItem } from "../types/media";
import { PosterArtwork } from "./PosterArtwork";

type Props = {
  item: MediaItem;
  onOpenDetail: (item: MediaItem) => void;
};

export function PosterCard({ item, onOpenDetail }: Props) {
  const badgeText =
    item.quality_tag && item.rating >= 9.0
      ? item.quality_tag
      : item.rating.toFixed(1);

  return (
    <button className="poster-card" onClick={() => onOpenDetail(item)}>
      <div className="poster-frame">
        <div className="poster-art">
          <PosterArtwork item={item} widthHint={360} />
        </div>
        <span className="poster-badge-tr tnum">{badgeText}</span>
      </div>
      <div className="poster-title">{item.title}</div>
      <div className="poster-meta tnum">
        {item.year} · {item.category}
      </div>
      <div className="poster-src-badges">
        {(item.source_badges || []).slice(0, 2).map((b, idx) => (
          <span key={`${b.provider}-${b.label}-${idx}`} className={`mini-tag ${b.provider}`}>
            {b.label}
          </span>
        ))}
      </div>
    </button>
  );
}
