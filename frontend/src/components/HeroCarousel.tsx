import { useEffect, useRef, useState } from "react";
import type { MediaItem } from "../types/media";
import { PosterArtwork } from "./PosterArtwork";

type Props = {
  items: MediaItem[];
  onOpenDetail: (item: MediaItem) => void;
};

export function HeroCarousel({ items, onOpenDetail }: Props) {
  const viewportRef = useRef<HTMLDivElement>(null);
  const len = items.length;
  const [trackIdx, setTrackIdx] = useState(1);
  const [dragging, setDragging] = useState(false);
  const [dragOffsetPx, setDragOffsetPx] = useState(0);
  const gestureRef = useRef<{
    active: boolean;
    startX: number;
    deltaX: number;
    swiped: boolean;
    slideId: string | null;
  }>({
    active: false,
    startX: 0,
    deltaX: 0,
    swiped: false,
    slideId: null,
  });

  useEffect(() => {
    setTrackIdx(1);
    setDragging(false);
    setDragOffsetPx(0);
  }, [len]);

  if (len === 0) return null;

  const activeRealIdx = ((trackIdx - 1) % len + len) % len;
  const loopSlides = len > 1 ? [items[len - 1], ...items, items[0]] : [items[0]];

  const normalizeBoundary = () => {
    if (len <= 1) return;
    if (trackIdx === 0) {
      setDragging(true);
      setTrackIdx(len);
      requestAnimationFrame(() => requestAnimationFrame(() => setDragging(false)));
    } else if (trackIdx === len + 1) {
      setDragging(true);
      setTrackIdx(1);
      requestAnimationFrame(() => requestAnimationFrame(() => setDragging(false)));
    }
  };

  const handlePointerDown = (e: React.PointerEvent<HTMLDivElement>) => {
    if ((e.target as HTMLElement).closest("[data-hero-dot]")) return;
    if (len <= 1) {
      gestureRef.current = {
        active: true,
        startX: e.clientX,
        deltaX: 0,
        swiped: false,
        slideId: items[0].id,
      };
      return;
    }
    normalizeBoundary();
    const slideEl = (e.target as HTMLElement).closest("[data-hero-id]") as HTMLElement | null;
    gestureRef.current = {
      active: true,
      startX: e.clientX,
      deltaX: 0,
      swiped: false,
      slideId: slideEl?.dataset.heroId || items[activeRealIdx].id,
    };
    setDragging(true);
    try {
      viewportRef.current?.setPointerCapture(e.pointerId);
    } catch {
      // ignore
    }
  };

  const handlePointerMove = (e: React.PointerEvent<HTMLDivElement>) => {
    if (!gestureRef.current.active || len <= 1) return;
    const dx = e.clientX - gestureRef.current.startX;
    gestureRef.current.deltaX = dx;
    if (Math.abs(dx) > 8) gestureRef.current.swiped = true;
    setDragOffsetPx(dx);
  };

  const handlePointerEnd = (e: React.PointerEvent<HTMLDivElement>, cancelled = false) => {
    const g = gestureRef.current;
    if (!g.active) return;
    g.active = false;
    setDragging(false);
    setDragOffsetPx(0);
    try {
      viewportRef.current?.releasePointerCapture(e.pointerId);
    } catch {
      // ignore
    }

    const width = Math.max(1, viewportRef.current?.clientWidth || 360);
    const threshold = Math.max(36, width * 0.14);
    if (len > 1) {
      if (g.deltaX <= -threshold) {
        setTrackIdx((prev) => Math.min(len + 1, prev + 1));
      } else if (g.deltaX >= threshold) {
        setTrackIdx((prev) => Math.max(0, prev - 1));
      }
    }
    if (!cancelled && !g.swiped) {
      const target = items.find((x) => x.id === g.slideId) || items[activeRealIdx];
      if (target) onOpenDetail(target);
    }
  };

  const baseIdx = len > 1 ? trackIdx : 0;
  const vpWidth = Math.max(1, viewportRef.current?.clientWidth || 360);
  const pct = -baseIdx * 100 + (dragOffsetPx / vpWidth) * 100;

  return (
    <div
      ref={viewportRef}
      className="hero-viewport"
      role="region"
      aria-label="精选轮播"
      onPointerDown={handlePointerDown}
      onPointerMove={handlePointerMove}
      onPointerUp={(e) => handlePointerEnd(e, false)}
      onPointerCancel={(e) => handlePointerEnd(e, true)}
    >
      <div
        className={`hero-track${dragging ? " dragging" : ""}`}
        style={{ transform: `translateX(${pct}%)` }}
        onTransitionEnd={normalizeBoundary}
      >
        {loopSlides.map((item, idx) => (
          <div key={`${item.id}-${idx}`} className="hero-slide" data-hero-id={item.id}>
            <PosterArtwork item={item} widescreen widthHint={720} />
            <div className="hero-grad" />
            <div className="hero-caption">
              <div className="hero-title">{item.title}</div>
              <div className="hero-tags tnum">
                <span className="pill-tag accent">{item.quality_tag}</span>
                <span>{item.rating.toFixed(1)} 分</span>
                <span>
                  {item.category} · {(item.tags || []).join(" / ")}
                </span>
              </div>
            </div>
          </div>
        ))}
      </div>
      {len > 1 && (
        <div className="hero-dots">
          {items.map((item, idx) => (
            <button
              key={item.id}
              type="button"
              data-hero-dot={idx}
              className={`hero-dot${idx === activeRealIdx ? " active" : ""}`}
              aria-label={`轮播第 ${idx + 1} 项`}
              onClick={(e) => {
                e.stopPropagation();
                setTrackIdx(idx + 1);
              }}
            />
          ))}
        </div>
      )}
    </div>
  );
}
