import { useState } from "react";
import { proxiedImageUrl } from "../api/client";
import type { MediaItem } from "../types/media";

type Props = {
  item: Pick<MediaItem, "id" | "title" | "en" | "palette" | "poster_url" | "backdrop_url">;
  widescreen?: boolean;
  widthHint?: number;
};

export function PosterArtwork({ item, widescreen = false, widthHint }: Props) {
  const [failed, setFailed] = useState(false);
  const rawUrl = widescreen ? item.backdrop_url || item.poster_url : item.poster_url;
  const imgUrl = rawUrl ? proxiedImageUrl(rawUrl, widthHint) : "";

  const [c1, c2, acc] = item.palette || ["#0E1726", "#1E3250", "#3B82F6"];
  const w = widescreen ? 640 : 320;
  const h = widescreen ? 360 : 480;
  const cx = widescreen ? 490 : 220;
  const cy = widescreen ? 130 : 160;
  const r = widescreen ? 145 : 105;
  const gradId = `g-${item.id}-${widescreen ? "w" : "p"}`;

  return (
    <span className="artwork-box">
      <svg viewBox={`0 0 ${w} ${h}`} xmlns="http://www.w3.org/2000/svg" preserveAspectRatio="xMidYMid slice">
        <defs>
          <linearGradient id={gradId} x1="0" y1="0" x2="1" y2="1">
            <stop offset="0%" stopColor={c1} />
            <stop offset="100%" stopColor={c2} />
          </linearGradient>
        </defs>
        <rect width={w} height={h} fill={`url(#${gradId})`} />
        <circle cx={cx} cy={cy} r={r} fill="none" stroke={acc} strokeOpacity="0.26" strokeWidth="1.4" />
        <circle cx={cx} cy={cy} r={Math.round(r * 0.58)} fill={acc} fillOpacity="0.11" />
        {!widescreen && (
          <>
            <line x1="20" y1={h - 94} x2={w - 20} y2={h - 94} stroke="#ffffff" strokeOpacity="0.12" strokeWidth="1" />
            <text
              x="20"
              y={h - 58}
              fill="#F3F4F6"
              fontFamily="-apple-system,PingFang SC,sans-serif"
              fontSize="22"
              fontWeight="700"
            >
              {item.title.slice(0, 11)}
            </text>
            <text
              x="20"
              y={h - 32}
              fill="#D1D5DB"
              fillOpacity="0.72"
              fontFamily="ui-monospace,monospace"
              fontSize="10"
              letterSpacing="1.4"
            >
              {(item.en || "MEDIAVAULT").slice(0, 22)}
            </text>
          </>
        )}
      </svg>
      {imgUrl && !failed && (
        <img
          className="artwork-img"
          src={imgUrl}
          alt={item.title}
          loading="lazy"
          decoding="async"
          onError={() => setFailed(true)}
        />
      )}
    </span>
  );
}

