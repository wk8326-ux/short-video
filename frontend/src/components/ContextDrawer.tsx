import { useEffect, useRef } from "react";
import type {
  AspectMode,
  DecoderPreference,
  DrawerMode,
  EpisodeItem,
  MediaRoute,
  PlayInfo,
  QualityFilter,
  SortMode,
} from "../types/media";
import { CloseIcon, FlagIcon, RefreshIcon } from "./Icons";

type Props = {
  mode: DrawerMode | null;
  sideMode: boolean;
  sort: SortMode;
  qualityFilter: QualityFilter;
  decoder: DecoderPreference;
  aspect: AspectMode;
  routes: MediaRoute[];
  activeRouteId: string | null;
  episodes: EpisodeItem[];
  currentEpisode: number;
  playInfo: PlayInfo | null;
  subtitlesOn: boolean;
  subTrackIdx: number;
  audioTrackIdx: number;
  subOffset: number;
  onClose: () => void;
  onSortChange: (sort: SortMode) => void;
  onQualityChange: (q: QualityFilter) => void;
  onDecoderChange: (dec: DecoderPreference) => void;
  onAspectChange: (asp: AspectMode) => void;
  onPickRoute: (routeId: string) => void;
  onPingRoutes: () => void;
  onReportRouteFailure: (sourceId: string) => void;
  onPickEpisode: (epNum: number) => void;
  onPickAudioTrack: (idx: number) => void;
  onPickSubTrack: (idx: number) => void;
  onSubOffsetChange: (val: number) => void;
  onToast: (msg: string) => void;
};

const TITLES: Record<DrawerMode, string> = {
  sortFilter: "排序与筛选",
  decoderPicker: "默认解码内核",
  routes: "切换线路",
  episodes: "选集",
  subtitles: "音轨与字幕",
  cast: "投屏设备",
  settings: "解码与画面",
};

const DECODERS: DecoderPreference[] = ["Web 原生 / HLS.js", "Media3 (EXO)", "软件兼容解码"];
const ASPECTS: AspectMode[] = ["适应", "填充", "16:9", "4:3"];
const SORTS: Array<{ k: SortMode; l: string }> = [
  { k: "hot", l: "按热度" },
  { k: "rating", l: "按评分" },
  { k: "year", l: "按年份" },
];

export function ContextDrawer({
  mode,
  sideMode,
  sort,
  qualityFilter,
  decoder,
  aspect,
  routes,
  activeRouteId,
  episodes,
  currentEpisode,
  playInfo,
  subtitlesOn,
  subTrackIdx,
  audioTrackIdx,
  subOffset,
  onClose,
  onSortChange,
  onQualityChange,
  onDecoderChange,
  onAspectChange,
  onPickRoute,
  onPingRoutes,
  onReportRouteFailure,
  onPickEpisode,
  onPickAudioTrack,
  onPickSubTrack,
  onSubOffsetChange,
  onToast,
}: Props) {
  const activeEpRef = useRef<HTMLButtonElement>(null);

  useEffect(() => {
    if (mode !== "episodes") return;
    const id = requestAnimationFrame(() => {
      activeEpRef.current?.scrollIntoView({ block: "center", behavior: "smooth" });
    });
    return () => cancelAnimationFrame(id);
  }, [mode, currentEpisode]);

  if (!mode) return null;

  const title = mode === "episodes" ? `选集 (${episodes.length})` : TITLES[mode];
  const audioTracks = playInfo?.audio_tracks?.length ? playInfo.audio_tracks : ["默认音轨"];
  const subTracks = playInfo?.subtitles || [];

  return (
    <div
      className={`drawer-backdrop${sideMode ? " side-mode" : ""}`}
      role="dialog"
      aria-modal="true"
      aria-label={title}
      onClick={(e) => {
        if (e.target === e.currentTarget) onClose();
      }}
    >
      <div className="drawer-sheet">
        <div className="sheet-head">
          <span className="sheet-title">{title}</span>
          <div className="sheet-head-actions">
            {mode === "routes" && (
              <button
                type="button"
                className="icon-btn"
                title="全源测速"
                aria-label="全源测速"
                onClick={onPingRoutes}
              >
                <RefreshIcon />
              </button>
            )}
            <button type="button" className="icon-btn" aria-label="关闭" onClick={onClose}>
              <CloseIcon />
            </button>
          </div>
        </div>

        <div className="sheet-body">
          {mode === "sortFilter" && (
            <>
              <div className="form-label">排序方式</div>
              <div className="chip-group">
                {SORTS.map((opt) => (
                  <button
                    key={opt.k}
                    type="button"
                    className={`chip${sort === opt.k ? " active" : ""}`}
                    onClick={() => onSortChange(opt.k)}
                  >
                    {opt.l}
                  </button>
                ))}
              </div>
              <div className="form-label form-label-mt">画质筛选</div>
              <div className="chip-group">
                {(["全部", "4K"] as QualityFilter[]).map((q) => (
                  <button
                    key={q}
                    type="button"
                    className={`chip${qualityFilter === q ? " active" : ""}`}
                    onClick={() => onQualityChange(q)}
                  >
                    {q === "4K" ? "仅看 4K" : "全部画质"}
                  </button>
                ))}
              </div>
            </>
          )}

          {mode === "decoderPicker" &&
            DECODERS.map((d) => (
              <button
                key={d}
                type="button"
                className={`route-card${decoder === d ? " active" : ""}`}
                onClick={() => {
                  onDecoderChange(d);
                  onClose();
                }}
              >
                <span>{d}</span>
                {decoder === d && <span className="pill-tag accent">当前</span>}
              </button>
            ))}

          {mode === "routes" &&
            (routes.length === 0 ? (
              <div className="empty-state empty-state-compact">
                <div>无可用线路</div>
                <p>请前往「设置」启用或添加资源源。</p>
              </div>
            ) : (
              routes.map((r) => {
                const isCur = r.route_id === activeRouteId;
                const dotCls =
                  r.circuit === "OPEN" ? "err" : r.latency > 90 ? "warn" : "";
                return (
                  <div key={r.route_id} className={`route-card${isCur ? " active" : ""}`}>
                    <button
                      type="button"
                      className="route-card-pick"
                      onClick={() => {
                        onPickRoute(r.route_id);
                        onClose();
                      }}
                    >
                      <div className="route-card-head">
                        <span>{r.short_name}</span>
                        <span className={`pill-tag ${r.provider === "alist" ? "ok" : "accent"}`}>
                          {r.protocol}
                        </span>
                      </div>
                      <div className="route-card-sub tnum">
                        {r.quality} · {r.episodes.length} 集
                      </div>
                    </button>
                    <div className="route-card-right tnum">
                      <span className="route-latency">
                        <span className={`dot ${dotCls}`} />
                        {r.latency}ms
                      </span>
                      <button
                        type="button"
                        className="icon-btn icon-btn-compact"
                        title="上报失效"
                        aria-label={`上报 ${r.short_name} 失效`}
                        onClick={() => onReportRouteFailure(r.source_id)}
                      >
                        <FlagIcon />
                      </button>
                    </div>
                  </div>
                );
              })
            ))}

          {mode === "episodes" && (
            <div className="ep-grid-5">
              {episodes.map((ep) => {
                const active = ep.num === currentEpisode;
                return (
                  <button
                    key={ep.episode_id}
                    ref={active ? activeEpRef : undefined}
                    type="button"
                    className={`ep-cell tnum${active ? " active" : ""}`}
                    onClick={() => {
                      onPickEpisode(ep.num);
                      onClose();
                    }}
                  >
                    {ep.num}
                  </button>
                );
              })}
            </div>
          )}

          {mode === "subtitles" && (
            <>
              <div className="form-label">音轨</div>
              {audioTracks.map((a, idx) => (
                <button
                  key={`${a}-${idx}`}
                  type="button"
                  className={`route-card${audioTrackIdx === idx ? " active" : ""}`}
                  onClick={() => {
                    onPickAudioTrack(idx);
                    onToast("已切换音轨");
                  }}
                >
                  <span>{a}</span>
                  {audioTrackIdx === idx && <span className="pill-tag accent">当前</span>}
                </button>
              ))}
              <div className="form-label form-label-mt">字幕</div>
              <button
                type="button"
                className={`route-card${!subtitlesOn ? " active" : ""}`}
                onClick={() => onPickSubTrack(-1)}
              >
                <span>关闭字幕</span>
              </button>
              {subTracks.map((sub, idx) => (
                <button
                  key={`${sub.title}-${idx}`}
                  type="button"
                  className={`route-card${subtitlesOn && subTrackIdx === idx ? " active" : ""}`}
                  onClick={() => onPickSubTrack(idx)}
                >
                  <span>{sub.title}</span>
                  {subtitlesOn && subTrackIdx === idx && (
                    <span className="pill-tag accent">当前</span>
                  )}
                </button>
              ))}
              <div className="form-label form-label-mt form-label-row">
                <span>时间轴微调</span>
                <span className="tnum mono">
                  {subOffset >= 0 ? "+" : ""}
                  {subOffset.toFixed(1)}s
                </span>
              </div>
              <input
                type="range"
                className="form-range"
                min="-2"
                max="2"
                step="0.1"
                value={subOffset}
                onChange={(e) => onSubOffsetChange(Number(e.target.value))}
              />
            </>
          )}

          {mode === "cast" && (
            <div className="empty-state empty-state-compact">
              <div>浏览器远程投屏</div>
              <p>当前浏览器环境请使用系统投屏（AirPlay / Chrome Cast）或切换移动端原生客户端。</p>
            </div>
          )}

          {mode === "settings" && (
            <>
              <div className="form-label">解码内核</div>
              <div className="chip-group">
                {DECODERS.map((d) => (
                  <button
                    key={d}
                    type="button"
                    className={`chip${decoder === d ? " active" : ""}`}
                    onClick={() => {
                      onDecoderChange(d);
                      onToast(`内核偏好：${d}`);
                    }}
                  >
                    {d}
                  </button>
                ))}
              </div>
              <div className="form-label form-label-mt">画面比例</div>
              <div className="chip-group">
                {ASPECTS.map((a) => (
                  <button
                    key={a}
                    type="button"
                    className={`chip${aspect === a ? " active" : ""}`}
                    onClick={() => {
                      onAspectChange(a);
                      onToast(`画面比例：${a}`);
                    }}
                  >
                    {a}
                  </button>
                ))}
              </div>
            </>
          )}
        </div>
      </div>
    </div>
  );
}
