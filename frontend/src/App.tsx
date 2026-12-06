import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
  ApiError,
  clearAllHistory,
  deleteFavorite,
  deleteHistoryItem,
  deleteSource,
  fetchDetail,
  fetchExplore,
  fetchFavorites,
  fetchHistory,
  fetchSources,
  getAuthStatus,
  logout,
  pingAllSources,
  putFavorite,
  reportSourceFailure,
  saveHistory,
  setUnauthorizedHandler,
  updateSource,
} from "./api/client";
import { AuthGate } from "./components/AuthGate";
import { CatalogTab } from "./components/CatalogTab";
import { ConfirmModal } from "./components/ConfirmModal";
import { ContextDrawer } from "./components/ContextDrawer";
import { DetailView } from "./components/DetailView";
import { FavoritesTab } from "./components/FavoritesTab";
import { HistoryView } from "./components/HistoryView";
import { NavTabIcon } from "./components/Icons";
import { PlayerView } from "./components/PlayerView";
import { SearchTab } from "./components/SearchTab";
import { SettingsTab } from "./components/SettingsTab";
import { SourceModal } from "./components/SourceModal";
import type {
  AspectMode,
  DecoderPreference,
  DrawerMode,
  FavoriteRecord,
  MainTab,
  MediaDetail,
  MediaItem,
  MediaSourceItem,
  PlayInfo,
  QualityFilter,
  SortMode,
  SourceFilter,
  ThemeMode,
  WatchHistoryRecord,
} from "./types/media";

const PREFS_STORAGE_KEY = "mediavault_dual_track_prefs_v1";

type LocalPrefs = {
  theme: ThemeMode;
  tab: MainTab;
  category: string;
  sort: SortMode;
  qualityFilter: QualityFilter;
  recentSearches: string[];
  selectedRouteByItem: Record<string, string>;
  decoder: DecoderPreference;
  aspect: AspectMode;
};

const DEFAULT_PREFS: LocalPrefs = {
  theme: "dark",
  tab: "catalog",
  category: "全部",
  sort: "hot",
  qualityFilter: "全部",
  recentSearches: [],
  selectedRouteByItem: {},
  decoder: "Web 原生 / HLS.js",
  aspect: "适应",
};

function loadPrefs(): LocalPrefs {
  try {
    const raw = localStorage.getItem(PREFS_STORAGE_KEY);
    if (!raw) return DEFAULT_PREFS;
    return { ...DEFAULT_PREFS, ...JSON.parse(raw) };
  } catch {
    return DEFAULT_PREFS;
  }
}

export default function App() {
  const [authState, setAuthState] = useState<"checking" | "signed-in" | "signed-out">("checking");
  const [authError, setAuthError] = useState("");

  useEffect(() => {
    setUnauthorizedHandler(() => {
      setAuthState("signed-out");
    });
    const controller = new AbortController();
    void getAuthStatus(controller.signal)
      .then((res) => {
        setAuthState(res.authenticated ? "signed-in" : "signed-out");
      })
      .catch((err: unknown) => {
        if (err instanceof DOMException && err.name === "AbortError") return;
        setAuthError("暂时无法连接服务器");
        setAuthState("signed-out");
      });
    return () => {
      controller.abort();
      setUnauthorizedHandler(null);
    };
  }, []);

  if (authState === "checking") {
    return (
      <main className="auth-gate">
        <div className="spinner" aria-label="正在检查登录状态" />
      </main>
    );
  }

  if (authState === "signed-out") {
    return (
      <AuthGate
        initialError={authError}
        onAuthenticated={() => {
          setAuthError("");
          setAuthState("signed-in");
        }}
      />
    );
  }

  return <MediaVaultShell onSignedOut={() => setAuthState("signed-out")} />;
}

function MediaVaultShell({ onSignedOut }: { onSignedOut: () => void }) {
  const [prefs, setPrefs] = useState<LocalPrefs>(loadPrefs);
  const updatePrefs = useCallback((patch: Partial<LocalPrefs>) => {
    setPrefs((prev) => {
      const next = { ...prev, ...patch };
      try {
        localStorage.setItem(PREFS_STORAGE_KEY, JSON.stringify(next));
      } catch {
        // ignore storage quota errors
      }
      return next;
    });
  }, []);

  useEffect(() => {
    document.documentElement.dataset.theme = prefs.theme;
  }, [prefs.theme]);

  const [toastMsg, setToastMsg] = useState("");
  const toastTimerRef = useRef<number | null>(null);
  const showToast = useCallback((msg: string) => {
    setToastMsg(msg);
    if (toastTimerRef.current !== null) window.clearTimeout(toastTimerRef.current);
    toastTimerRef.current = window.setTimeout(() => setToastMsg(""), 2200);
  }, []);

  // Catalog state
  const [categories, setCategories] = useState<string[]>([
    "全部",
    "剧集",
    "电影",
    "动漫",
    "纪录片",
    "综艺",
  ]);
  const [heroItems, setHeroItems] = useState<MediaItem[]>([]);
  const [catalogItems, setCatalogItems] = useState<MediaItem[]>([]);
  const [catalogLoading, setCatalogLoading] = useState(true);
  const [catalogError, setCatalogError] = useState("");

  // Server-backed favorites, history, sources
  const [favorites, setFavorites] = useState<FavoriteRecord[]>([]);
  const [history, setHistory] = useState<WatchHistoryRecord[]>([]);
  const [sources, setSources] = useState<MediaSourceItem[]>([]);
  const [pingingSources, setPingingSources] = useState(false);

  // Search state
  const [searchQuery, setSearchQuery] = useState("");
  const [searchSourceFilter, setSearchSourceFilter] = useState<SourceFilter>("all");

  // Subviews & Modals
  const [historyOpen, setHistoryOpen] = useState(false);
  const [detailOpen, setDetailOpen] = useState(false);
  const [detailLoading, setDetailLoading] = useState(false);
  const [detailError, setDetailError] = useState("");
  const [activeDetail, setActiveDetail] = useState<MediaDetail | null>(null);

  const [playerOpen, setPlayerOpen] = useState(false);
  const [playerInitEp, setPlayerInitEp] = useState(1);
  const [playerInitPos, setPlayerInitPos] = useState(0);
  const [playerFullscreen, setPlayerFullscreen] = useState(false);
  const [playerRouteId, setPlayerRouteId] = useState<string | null>(null);
  const [playerEpisode, setPlayerEpisode] = useState(1);
  const [playerPlayInfo, setPlayerPlayInfo] = useState<PlayInfo | null>(null);
  const [subtitlesOn, setSubtitlesOn] = useState(true);
  const [subTrackIdx, setSubTrackIdx] = useState(0);
  const [audioTrackIdx, setAudioTrackIdx] = useState(0);
  const [subOffset, setSubOffset] = useState(0);
  const [playerCmd, setPlayerCmd] = useState<{
    type: "switchRoute" | "switchEpisode" | "audioTrack";
    value: string | number;
    seq: number;
  } | null>(null);

  const [drawerMode, setDrawerMode] = useState<DrawerMode | null>(null);
  const [sourceModalOpen, setSourceModalOpen] = useState(false);
  const [editingSource, setEditingSource] = useState<MediaSourceItem | null>(null);
  const [confirmModal, setConfirmModal] = useState<{
    title: string;
    message: string;
    confirmLabel?: string;
    onConfirm: () => void;
  } | null>(null);

  // Sync body scroll lock
  useEffect(() => {
    const locked = historyOpen || detailOpen || playerOpen;
    document.body.classList.toggle("modal-open", locked);
    return () => document.body.classList.remove("modal-open");
  }, [historyOpen, detailOpen, playerOpen]);

  const loadExplore = useCallback(async () => {
    setCatalogLoading(true);
    setCatalogError("");
    try {
      const res = await fetchExplore({
        category: prefs.category,
        sort: prefs.sort,
        quality: prefs.qualityFilter,
        limit: 90,
      });
      if (res.categories?.length) setCategories(res.categories);
      setHeroItems(res.hero || []);
      setCatalogItems(res.items || []);
    } catch (err) {
      setCatalogError(err instanceof ApiError ? err.message : "网络或接口超时");
    } finally {
      setCatalogLoading(false);
    }
  }, [prefs.category, prefs.qualityFilter, prefs.sort]);

  const loadFavorites = useCallback(async () => {
    try {
      setFavorites(await fetchFavorites());
    } catch {
      // handled globally if 401
    }
  }, []);

  const loadHistory = useCallback(async () => {
    try {
      setHistory(await fetchHistory());
    } catch {
      // ignore
    }
  }, []);

  const loadSources = useCallback(async () => {
    try {
      setSources(await fetchSources());
    } catch {
      // ignore
    }
  }, []);

  useEffect(() => {
    void loadExplore();
  }, [loadExplore]);

  useEffect(() => {
    void loadFavorites();
    void loadHistory();
    void loadSources();
  }, [loadFavorites, loadHistory, loadSources]);

  const favoriteIds = useMemo(
    () => new Set(favorites.map((f) => f.item_id)),
    [favorites],
  );

  const openDetailForItem = useCallback(
    async (itemOrId: MediaItem | string) => {
      const id = typeof itemOrId === "string" ? itemOrId : itemOrId.id;
      setDetailOpen(true);
      setDetailLoading(true);
      setDetailError("");
      try {
        const d = await fetchDetail(id);
        setActiveDetail(d);
      } catch (err) {
        setDetailError(err instanceof ApiError ? err.message : "详情加载失败");
      } finally {
        setDetailLoading(false);
      }
    },
    [],
  );

  const getSelectedRouteForDetail = useCallback(
    (detail: MediaDetail | null) => {
      if (!detail || !detail.routes.length) return null;
      const savedId = prefs.selectedRouteByItem[detail.id];
      if (savedId) {
        const hit = detail.routes.find((r) => r.route_id === savedId);
        if (hit) return hit;
      }
      return detail.routes[0];
    },
    [prefs.selectedRouteByItem],
  );

  const activeDetailRoute = getSelectedRouteForDetail(activeDetail);

  const startPlayerWithDetail = useCallback(
    (detail: MediaDetail, ep: number, posSec: number, routeIdOverride?: string | null) => {
      const route =
        (routeIdOverride
          ? detail.routes.find((r) => r.route_id === routeIdOverride)
          : null) || getSelectedRouteForDetail(detail);
      setActiveDetail(detail);
      setPlayerRouteId(route?.route_id ?? null);
      setPlayerEpisode(ep);
      setPlayerInitEp(ep);
      setPlayerInitPos(posSec);
      setPlayerPlayInfo(null);
      setPlayerOpen(true);
    },
    [getSelectedRouteForDetail],
  );

  const handleResumeHistory = useCallback(
    async (record: WatchHistoryRecord) => {
      try {
        const detail = await fetchDetail(record.item_id);
        startPlayerWithDetail(detail, record.episode, record.position_sec, record.route_id);
      } catch (err) {
        showToast(err instanceof ApiError ? err.message : "无法打开续播项目");
      }
    },
    [showToast, startPlayerWithDetail],
  );

  const handleToggleFavorite = useCallback(
    async (item: MediaItem) => {
      const exists = favoriteIds.has(item.id);
      try {
        if (exists) {
          await deleteFavorite(item.id);
          setFavorites((prev) => prev.filter((f) => f.item_id !== item.id));
          showToast(`已取消收藏《${item.title}》`);
        } else {
          const saved = await putFavorite(item);
          setFavorites((prev) => [saved, ...prev.filter((f) => f.item_id !== item.id)]);
          showToast(`已收藏《${item.title}》`);
        }
      } catch (err) {
        showToast(err instanceof ApiError ? err.message : "收藏操作失败");
      }
    },
    [favoriteIds, showToast],
  );

  const handlePingAllSources = useCallback(async () => {
    setPingingSources(true);
    try {
      const res = await pingAllSources();
      setSources(res.items);
      if (activeDetail) {
        void fetchDetail(activeDetail.id)
          .then((d) => setActiveDetail(d))
          .catch(() => undefined);
      }
      showToast("已完成全源测速");
    } catch (err) {
      showToast(err instanceof ApiError ? err.message : "测速失败");
    } finally {
      setPingingSources(false);
    }
  }, [activeDetail, showToast]);

  const handleToggleSource = useCallback(
    async (src: MediaSourceItem) => {
      try {
        const updated = await updateSource(src.id, {
          name: src.name,
          provider: src.provider,
          baseUrl: src.baseUrl,
          rootPath: src.rootPath || "/",
          rootPaths: src.rootPaths?.length ? src.rootPaths : [src.rootPath || "/"],
          section: src.section,
          anonymous: src.anonymous,
          token: "",
          quality: src.quality || "自动",
          enabled: !src.enabled,
        });
        setSources((prev) => prev.map((x) => (x.id === src.id ? updated : x)));
        showToast(updated.enabled ? `已启用「${src.name}」` : `已停用「${src.name}」`);
        void loadExplore();
      } catch (err) {
        showToast(err instanceof ApiError ? err.message : "更新源状态失败");
      }
    },
    [loadExplore, showToast],
  );

  const handleDeleteSource = useCallback(
    (src: MediaSourceItem) => {
      setConfirmModal({
        title: "删除资源源",
        message: `确认删除「${src.name}」及其索引数据吗？`,
        confirmLabel: "删除",
        onConfirm: () => {
          setConfirmModal(null);
          void deleteSource(src.id)
            .then(() => {
              setSources((prev) => prev.filter((x) => x.id !== src.id));
              showToast(`已删除「${src.name}」`);
              void loadExplore();
            })
            .catch((err) => {
              showToast(err instanceof ApiError ? err.message : "删除失败");
            });
        },
      });
    },
    [loadExplore, showToast],
  );

  const recommendations = useMemo(
    () => [...catalogItems].sort((a, b) => b.rating - a.rating).slice(0, 6),
    [catalogItems],
  );

  const playerActiveRoute = activeDetail
    ? activeDetail.routes.find((r) => r.route_id === playerRouteId) || activeDetail.routes[0] || null
    : null;
  const drawerRoutes = activeDetail?.routes || [];
  const drawerActiveRouteId = playerOpen
    ? playerActiveRoute?.route_id ?? null
    : activeDetailRoute?.route_id ?? null;

  return (
    <>
      <div className="mobile-shell">
        {prefs.tab === "catalog" && (
          <CatalogTab
            categories={categories}
            category={prefs.category}
            sort={prefs.sort}
            qualityFilter={prefs.qualityFilter}
            hero={heroItems}
            items={catalogItems}
            history={history}
            loading={catalogLoading}
            error={catalogError}
            onSelectCategory={(category) => updatePrefs({ category })}
            onOpenSortFilter={() => setDrawerMode("sortFilter")}
            onOpenHistory={() => setHistoryOpen(true)}
            onOpenDetail={(item) => void openDetailForItem(item)}
            onResumeHistory={(rec) => void handleResumeHistory(rec)}
            onRetry={() => void loadExplore()}
            onGoSettings={() => updatePrefs({ tab: "settings" })}
          />
        )}

        {prefs.tab === "favorites" && (
          <FavoritesTab
            favorites={favorites}
            onOpenDetail={(item) => void openDetailForItem(item)}
            onGoCatalog={() => updatePrefs({ tab: "catalog" })}
          />
        )}

        {prefs.tab === "search" && (
          <SearchTab
            query={searchQuery}
            sourceFilter={searchSourceFilter}
            recentSearches={prefs.recentSearches}
            recommendations={recommendations}
            enabledSourcesCount={sources.filter((s) => s.enabled).length}
            onQueryChange={setSearchQuery}
            onSourceFilterChange={setSearchSourceFilter}
            onAddRecentSearch={(kw) => {
              const clean = kw.trim();
              if (!clean) return;
              const next = [
                clean,
                ...prefs.recentSearches.filter((x) => x !== clean),
              ].slice(0, 8);
              updatePrefs({ recentSearches: next });
            }}
            onRemoveRecentSearch={(kw) =>
              updatePrefs({
                recentSearches: prefs.recentSearches.filter((x) => x !== kw),
              })
            }
            onClearRecentSearches={() => {
              updatePrefs({ recentSearches: [] });
              showToast("已清空最近搜索");
            }}
            onOpenDetail={(item) => void openDetailForItem(item)}
          />
        )}

        {prefs.tab === "settings" && (
          <SettingsTab
            theme={prefs.theme}
            decoder={prefs.decoder}
            sources={sources}
            pinging={pingingSources}
            onThemeChange={(theme) => updatePrefs({ theme })}
            onOpenDecoderPicker={() => setDrawerMode("decoderPicker")}
            onPingAllSources={() => void handlePingAllSources()}
            onAddSource={() => {
              setEditingSource(null);
              setSourceModalOpen(true);
            }}
            onEditSource={(src) => {
              setEditingSource(src);
              setSourceModalOpen(true);
            }}
            onToggleSource={(src) => void handleToggleSource(src)}
            onDeleteSource={handleDeleteSource}
            onLogout={() => {
              void logout().finally(() => onSignedOut());
            }}
          />
        )}

        <nav className="bottom-nav" aria-label="底部导航">
          {(
            [
              { tab: "catalog", label: "影视" },
              { tab: "favorites", label: "收藏" },
              { tab: "search", label: "搜索" },
              { tab: "settings", label: "设置" },
            ] as Array<{ tab: MainTab; label: string }>
          ).map(({ tab, label }) => {
            const active = prefs.tab === tab;
            return (
              <button
                key={tab}
                type="button"
                className={`bnav-btn${active ? " active" : ""}`}
                aria-current={active ? "page" : undefined}
                onClick={() => updatePrefs({ tab })}
              >
                <NavTabIcon tab={tab} active={active} />
                <span>{label}</span>
              </button>
            );
          })}
        </nav>
      </div>

      <HistoryView
        open={historyOpen}
        history={history}
        onClose={() => setHistoryOpen(false)}
        onPlayHistory={(rec) => void handleResumeHistory(rec)}
        onOpenDetail={(item) => void openDetailForItem(item)}
        onDeleteItem={(itemId) => {
          void deleteHistoryItem(itemId).then(() => {
            setHistory((prev) => prev.filter((x) => x.item_id !== itemId));
            showToast("已移除该条历史");
          });
        }}
        onClearAll={() =>
          setConfirmModal({
            title: "清空历史",
            message: "确认清空全部观看历史吗？",
            confirmLabel: "清空",
            onConfirm: () => {
              setConfirmModal(null);
              void clearAllHistory().then(() => {
                setHistory([]);
                showToast("已清空历史");
              });
            },
          })
        }
      />

      <DetailView
        open={detailOpen}
        loading={detailLoading}
        detail={activeDetail}
        error={detailError}
        activeRoute={activeDetailRoute}
        isFavorite={activeDetail ? favoriteIds.has(activeDetail.id) : false}
        historyRecord={
          activeDetail ? history.find((h) => h.item_id === activeDetail.id) : undefined
        }
        onClose={() => {
          setDetailOpen(false);
          setActiveDetail(null);
        }}
        onPlay={(ep, posSec) => {
          if (activeDetail) startPlayerWithDetail(activeDetail, ep, posSec);
        }}
        onToggleFavorite={() => {
          if (activeDetail) void handleToggleFavorite(activeDetail);
        }}
        onOpenRoutes={() => setDrawerMode("routes")}
        onRetry={() => {
          if (activeDetail) void openDetailForItem(activeDetail.id);
        }}
      />

      {playerOpen && activeDetail && (
        <PlayerView
          open={playerOpen}
          detail={activeDetail}
          initialRouteId={playerInitEp ? playerRouteId : null}
          initialEpisode={playerInitEp}
          initialPositionSec={playerInitPos}
          isFavorite={favoriteIds.has(activeDetail.id)}
          decoder={prefs.decoder}
          aspect={prefs.aspect}
          drawerOpen={drawerMode !== null}
          externalCommand={playerCmd}
          onClose={() => {
            setPlayerOpen(false);
            void loadHistory();
          }}
          onToggleFavorite={() => void handleToggleFavorite(activeDetail)}
          onOpenDrawer={(mode) => setDrawerMode(mode)}
          onRouteChanged={(rid) => setPlayerRouteId(rid)}
          onEpisodeChanged={(ep) => setPlayerEpisode(ep)}
          onPlayInfoChanged={(info) => setPlayerPlayInfo(info)}
          onSaveHistory={(payload) => {
            void saveHistory({
              item: activeDetail,
              episode: payload.episode,
              episodesCount: activeDetail.episodes_count,
              positionSec: payload.positionSec,
              durationSec: payload.durationSec,
              routeId: payload.routeId,
            })
              .then((saved) => {
                setHistory((prev) => [
                  saved,
                  ...prev.filter((x) => x.item_id !== saved.item_id),
                ]);
              })
              .catch(() => undefined);
          }}
          onDiagnoseAndRetry={handlePingAllSources}
          onSearchOtherSources={(title) => {
            setDetailOpen(false);
            setActiveDetail(null);
            setSearchQuery(title);
            updatePrefs({ tab: "search" });
          }}
          onFullscreenChange={setPlayerFullscreen}
          onToast={showToast}
        />
      )}

      <ContextDrawer
        mode={drawerMode}
        sideMode={playerOpen && playerFullscreen}
        sort={prefs.sort}
        qualityFilter={prefs.qualityFilter}
        decoder={prefs.decoder}
        aspect={prefs.aspect}
        routes={drawerRoutes}
        activeRouteId={drawerActiveRouteId}
        episodes={playerActiveRoute?.episodes || activeDetailRoute?.episodes || []}
        currentEpisode={playerEpisode}
        playInfo={playerPlayInfo}
        subtitlesOn={subtitlesOn}
        subTrackIdx={subTrackIdx}
        audioTrackIdx={audioTrackIdx}
        subOffset={subOffset}
        onClose={() => setDrawerMode(null)}
        onSortChange={(sort) => updatePrefs({ sort })}
        onQualityChange={(qualityFilter) => updatePrefs({ qualityFilter })}
        onDecoderChange={(decoder) => {
          updatePrefs({ decoder });
          showToast(`已切至 ${decoder}`);
        }}
        onAspectChange={(aspect) => updatePrefs({ aspect })}
        onPickRoute={(rid) => {
          if (activeDetail) {
            updatePrefs({
              selectedRouteByItem: {
                ...prefs.selectedRouteByItem,
                [activeDetail.id]: rid,
              },
            });
          }
          if (playerOpen) {
            setPlayerCmd({ type: "switchRoute", value: rid, seq: Date.now() });
          }
        }}
        onPingRoutes={() => void handlePingAllSources()}
        onReportRouteFailure={(sourceId) => {
          void reportSourceFailure(sourceId).then(() => {
            showToast("已上报失效并标记熔断");
            if (activeDetail) {
              void fetchDetail(activeDetail.id)
                .then((d) => setActiveDetail(d))
                .catch(() => undefined);
            }
          });
        }}
        onPickEpisode={(epNum) => {
          if (playerOpen) {
            setPlayerCmd({ type: "switchEpisode", value: epNum, seq: Date.now() });
          }
        }}
        onPickAudioTrack={(idx) => {
          setAudioTrackIdx(idx);
          if (playerOpen) {
            setPlayerCmd({ type: "audioTrack", value: idx, seq: Date.now() });
          }
        }}
        onPickSubTrack={(idx) => {
          if (idx < 0) setSubtitlesOn(false);
          else {
            setSubtitlesOn(true);
            setSubTrackIdx(idx);
          }
        }}
        onSubOffsetChange={setSubOffset}
        onToast={showToast}
      />

      <SourceModal
        open={sourceModalOpen}
        editingSource={editingSource}
        onClose={() => {
          setSourceModalOpen(false);
          setEditingSource(null);
        }}
        onSaved={(msg) => {
          setSourceModalOpen(false);
          setEditingSource(null);
          showToast(msg);
          void loadSources();
          void loadExplore();
        }}
        onToast={showToast}
      />

      <ConfirmModal
        open={confirmModal !== null}
        title={confirmModal?.title || ""}
        message={confirmModal?.message || ""}
        confirmLabel={confirmModal?.confirmLabel}
        onConfirm={() => confirmModal?.onConfirm()}
        onCancel={() => setConfirmModal(null)}
      />

      {toastMsg && (
        <div className="toast" role="status" aria-live="polite">
          {toastMsg}
        </div>
      )}
    </>
  );
}
