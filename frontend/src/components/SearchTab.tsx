import { useEffect, useRef, useState } from "react";
import { fetchSearch } from "../api/client";
import type { MediaItem, SourceFilter } from "../types/media";
import { CloseIcon, SearchIcon, TrashIcon } from "./Icons";
import { PosterCard } from "./PosterCard";

type Props = {
  query: string;
  sourceFilter: SourceFilter;
  recentSearches: string[];
  recommendations: MediaItem[];
  enabledSourcesCount: number;
  onQueryChange: (q: string) => void;
  onSourceFilterChange: (filter: SourceFilter) => void;
  onAddRecentSearch: (kw: string) => void;
  onRemoveRecentSearch: (kw: string) => void;
  onClearRecentSearches: () => void;
  onOpenDetail: (item: MediaItem) => void;
};

const SOURCE_FILTERS: Array<{ k: SourceFilter; l: string }> = [
  { k: "all", l: "全部源" },
  { k: "alist", l: "仅 AList" },
  { k: "tvbox", l: "仅 TVBox" },
];

export function SearchTab({
  query,
  sourceFilter,
  recentSearches,
  recommendations,
  enabledSourcesCount,
  onQueryChange,
  onSourceFilterChange,
  onAddRecentSearch,
  onRemoveRecentSearch,
  onClearRecentSearches,
  onOpenDetail,
}: Props) {
  const inputRef = useRef<HTMLInputElement>(null);
  const [searching, setSearching] = useState(false);
  const [showProgress, setShowProgress] = useState(false);
  const [progressPct, setProgressPct] = useState(0);
  const [progressLabel, setProgressLabel] = useState("");
  const [results, setResults] = useState<MediaItem[]>([]);

  useEffect(() => {
    const clean = query.trim();
    if (!clean) {
      setSearching(false);
      setShowProgress(false);
      setResults([]);
      return;
    }

    const controller = new AbortController();
    setSearching(true);
    setShowProgress(true);
    setProgressPct(28);
    setProgressLabel(`正在并发检索 ${Math.max(1, enabledSourcesCount)} 个源...`);

    const timer = window.setTimeout(() => {
      void fetchSearch(clean, sourceFilter, controller.signal)
        .then((res) => {
          setProgressPct(100);
          setProgressLabel(
            `已完成 ${res.sources_completed}/${Math.max(1, res.sources_queried)} 个源检索 · 去重共 ${res.items.length} 项`,
          );
          setResults(res.items);
          setSearching(false);
          window.setTimeout(() => setShowProgress(false), 900);
        })
        .catch((err: unknown) => {
          if (err instanceof DOMException && err.name === "AbortError") return;
          setSearching(false);
          setProgressPct(100);
          setProgressLabel("检索部分源超时，请重试");
          window.setTimeout(() => setShowProgress(false), 1200);
        });
    }, 220);

    return () => {
      window.clearTimeout(timer);
      controller.abort();
    };
  }, [query, sourceFilter, enabledSourcesCount]);

  const hasQuery = Boolean(query.trim());

  return (
    <section aria-label="多源聚合搜索">
      <header className="topbar">
        <div className="search-box" role="search">
          <SearchIcon />
          <input
            ref={inputRef}
            type="search"
            placeholder="搜索片名、演员或标签"
            autoComplete="off"
            aria-label="搜索影视"
            value={query}
            onChange={(e) => onQueryChange(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === "Enter" && query.trim()) {
                onAddRecentSearch(query);
              }
            }}
          />
          {query && (
            <button
              type="button"
              className="icon-btn icon-btn-search-clear"
              title="清空"
              aria-label="清空搜索"
              onClick={() => {
                onQueryChange("");
                inputRef.current?.focus();
              }}
            >
              <CloseIcon className="ico ico-xs" />
            </button>
          )}
        </div>
      </header>

      {showProgress && (
        <div className="search-progress-wrap">
          <div className="search-progress-track">
            <div className="search-progress-bar" style={{ width: `${progressPct}%` }} />
          </div>
          <div className="search-progress-text tnum">
            <span>{progressLabel}</span>
            <span>去重聚合</span>
          </div>
        </div>
      )}

      <div className="page-body">
        {!hasQuery ? (
          <div className="search-idle-stack">
            {recentSearches.length > 0 && (
              <div>
                <div className="sec-head">
                  <span className="sec-title">最近搜索</span>
                  <button
                    type="button"
                    className="icon-btn icon-btn-compact"
                    title="清空最近搜索"
                    aria-label="清空最近搜索"
                    onClick={onClearRecentSearches}
                  >
                    <TrashIcon className="ico ico-xs" />
                  </button>
                </div>
                <div className="recent-wrap">
                  {recentSearches.map((kw) => (
                    <span key={kw} className="recent-chip">
                      <button
                        type="button"
                        className="recent-chip-btn"
                        onClick={() => onQueryChange(kw)}
                      >
                        {kw}
                      </button>
                      <button
                        type="button"
                        className="recent-chip-del"
                        aria-label={`删除 ${kw}`}
                        onClick={() => onRemoveRecentSearch(kw)}
                      >
                        ×
                      </button>
                    </span>
                  ))}
                </div>
              </div>
            )}

            <div>
              <div className="sec-head">
                <span className="sec-title">为你推荐</span>
                <span className="sec-sub">多源高分精选</span>
              </div>
              {recommendations.length === 0 ? (
                <div className="empty-state empty-state-compact">
                  <p>输入片名即可并发检索已启用的 AList 索引与 TVBox 站点。</p>
                </div>
              ) : (
                <div className="flat-list">
                  {recommendations.map((it, idx) => (
                    <button
                      key={it.id}
                      type="button"
                      className="rank-row"
                      onClick={() => onOpenDetail(it)}
                    >
                      <span className={`rank-num tnum${idx < 3 ? " top" : ""}`}>{idx + 1}</span>
                      <div className="row-info">
                        <div className="row-title">{it.title}</div>
                        <div className="row-sub tnum">
                          {it.year} · {it.category} · {(it.tags || []).join(" / ")}
                        </div>
                      </div>
                      <span className="pill-tag accent tnum">{it.rating.toFixed(1)}</span>
                    </button>
                  ))}
                </div>
              )}
            </div>
          </div>
        ) : (
          <div className="search-active-stack">
            <div className="chip-group">
              {SOURCE_FILTERS.map((opt) => (
                <button
                  key={opt.k}
                  type="button"
                  className={`chip${sourceFilter === opt.k ? " active" : ""}`}
                  onClick={() => onSourceFilterChange(opt.k)}
                >
                  {opt.l}
                </button>
              ))}
            </div>
            {searching ? (
              <div className="poster-grid">
                {Array.from({ length: 3 }, (_, i) => (
                  <div key={i} className="poster-card skeleton-card-inert">
                    <div className="poster-frame skeleton-box" />
                    <div className="skeleton-box skeleton-title-bar" />
                  </div>
                ))}
              </div>
            ) : results.length === 0 ? (
              <div className="empty-state">
                <SearchIcon className="ico" />
                <div>未找到匹配片源</div>
                <p>已遍历全部启用源，可更换关键词或切换数据源筛选重试。</p>
              </div>
            ) : (
              <div className="poster-grid">
                {results.map((item) => (
                  <PosterCard key={item.id} item={item} onOpenDetail={onOpenDetail} />
                ))}
              </div>
            )}
          </div>
        )}
      </div>
    </section>
  );
}
