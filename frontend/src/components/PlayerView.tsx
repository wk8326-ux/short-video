import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { ApiError, fetchPlayInfo, reportSourceFailure } from "../api/client";
import { attachPlaybackSource, type PlaybackSession } from "../playback";
import type {
  AspectMode,
  DecoderPreference,
  MediaDetail,
  MediaRoute,
  PlayerMachineState,
  PlayInfo,
} from "../types/media";
import {
  BackIcon,
  BookmarkIcon,
  CastIcon,
  FullscreenIcon,
  LockIcon,
  NextEpIcon,
  PauseSolidIcon,
  PipIcon,
  PlaySolidIcon,
  SettingsGearIcon,
} from "./Icons";
import { formatDuration } from "../utils/format";
import { PosterArtwork } from "./PosterArtwork";

type Props = {
  open: boolean;
  detail: MediaDetail;
  initialRouteId: string | null;
  initialEpisode: number;
  initialPositionSec: number;
  isFavorite: boolean;
  decoder: DecoderPreference;
  aspect: AspectMode;
  drawerOpen: boolean;
  onClose: () => void;
  onToggleFavorite: () => void;
  onOpenDrawer: (mode: "routes" | "episodes" | "subtitles" | "cast" | "settings") => void;
  onRouteChanged: (routeId: string) => void;
  onEpisodeChanged: (ep: number) => void;
  onPlayInfoChanged: (info: PlayInfo | null) => void;
  onSaveHistory: (payload: {
    episode: number;
    positionSec: number;
    durationSec: number;
    routeId: string | null;
  }) => void;
  onDiagnoseAndRetry: () => Promise<void>;
  onSearchOtherSources: (title: string) => void;
  onFullscreenChange: (fs: boolean) => void;
  onToast: (msg: string) => void;
  externalCommand?: {
    type: "switchRoute" | "switchEpisode" | "audioTrack";
    value: string | number;
    seq: number;
  } | null;
};

const SPEEDS = [0.75, 1.0, 1.25, 1.5, 2.0];

export function PlayerView({
  open,
  detail,
  initialRouteId,
  initialEpisode,
  initialPositionSec,
  isFavorite,
  decoder,
  aspect,
  drawerOpen,
  onClose,
  onToggleFavorite,
  onOpenDrawer,
  onRouteChanged,
  onEpisodeChanged,
  onPlayInfoChanged,
  onSaveHistory,
  onDiagnoseAndRetry,
  onSearchOtherSources,
  onFullscreenChange,
  onToast,
  externalCommand,
}: Props) {
  const stageRef = useRef<HTMLDivElement>(null);
  const videoRef = useRef<HTMLVideoElement>(null);
  const sessionRef = useRef<PlaybackSession | null>(null);
  const loadSeqRef = useRef(0);

  const [routeId, setRouteId] = useState<string | null>(initialRouteId);
  const [episode, setEpisode] = useState<number>(initialEpisode);
  const [machineState, setMachineState] = useState<PlayerMachineState>("PREPARING");
  const [prepText, setPrepText] = useState("正在解析站点线路...");
  const [bandwidthKbps, setBandwidthKbps] = useState(0);
  const [fatalErrorCode, setFatalErrorCode] = useState("ERR_PLAYBACK_FAILED");

  const [playing, setPlaying] = useState(false);
  const [currentTime, setCurrentTime] = useState(initialPositionSec);
  const [duration, setDuration] = useState(Math.max(1, detail.duration || 3600));
  const [speed, setSpeed] = useState(1.0);
  const [brightness, setBrightness] = useState(0.88);
  const [volume, setVolume] = useState(0.8);
  const [fullscreen, setFullscreen] = useState(false);
  const [locked, setLocked] = useState(false);
  const [lockDimmed, setLockDimmed] = useState(false);
  const [osdVisible, setOsdVisible] = useState(true);

  const [scrubbing, setScrubbing] = useState(false);
  const [scrubTarget, setScrubTarget] = useState(0);
  const [scrubPct, setScrubPct] = useState(0);

  const [centerHud, setCenterHud] = useState<{ main: string; delta?: string } | null>(null);
  const [speedPill, setSpeedPill] = useState(false);
  const [vertHud, setVertHud] = useState<{ side: "left" | "right"; pct: number } | null>(null);
  const [fallbackBar, setFallbackBar] = useState<{
    nextName: string;
    undoRouteId: string;
  } | null>(null);

  const [playInfo, setPlayInfo] = useState<PlayInfo | null>(null);

  const failedRoutesRef = useRef<Set<string>>(new Set());
  const osdTimerRef = useRef<number | null>(null);
  const lockDimTimerRef = useRef<number | null>(null);
  const hudTimerRef = useRef<number | null>(null);
  const snackTimerRef = useRef<number | null>(null);
  const lastHistorySaveRef = useRef<number>(0);

  const currentTimeRef = useRef(currentTime);
  currentTimeRef.current = currentTime;
  const durationRef = useRef(duration);
  durationRef.current = duration;
  const routeIdRef = useRef(routeId);
  routeIdRef.current = routeId;
  const episodeRef = useRef(episode);
  episodeRef.current = episode;
  const playingRef = useRef(playing);
  playingRef.current = playing;
  const machineStateRef = useRef(machineState);
  machineStateRef.current = machineState;
  const speedRef = useRef(speed);
  speedRef.current = speed;
  const lockedRef = useRef(locked);
  lockedRef.current = locked;
  const osdVisibleRef = useRef(osdVisible);
  osdVisibleRef.current = osdVisible;

  const routes = useMemo(() => detail.routes || [], [detail.routes]);
  const activeRoute: MediaRoute | null =
    routes.find((r) => r.route_id === routeId) || routes[0] || null;

  const persistProgress = useCallback(
    (force = false) => {
      const now = Date.now();
      if (!force && now - lastHistorySaveRef.current < 5000) return;
      lastHistorySaveRef.current = now;
      onSaveHistory({
        episode: episodeRef.current,
        positionSec: Math.floor(currentTimeRef.current),
        durationSec: Math.max(1, Math.floor(durationRef.current)),
        routeId: routeIdRef.current,
      });
    },
    [onSaveHistory],
  );

  const clearOsdTimer = useCallback(() => {
    if (osdTimerRef.current !== null) {
      window.clearTimeout(osdTimerRef.current);
      osdTimerRef.current = null;
    }
  }, []);

  const resetOsdTimer = useCallback(() => {
    clearOsdTimer();
    if (!open || !playingRef.current || drawerOpen || lockedRef.current) return;
    osdTimerRef.current = window.setTimeout(() => {
      setOsdVisible(false);
    }, 4500);
  }, [clearOsdTimer, drawerOpen, open]);

  const showOsd = useCallback(() => {
    if (lockedRef.current) return;
    setOsdVisible(true);
    resetOsdTimer();
  }, [resetOsdTimer]);

  const showTransientCenterHud = useCallback(
    (main: string, delta?: string, durationMs = 600) => {
      setCenterHud({ main, delta });
      if (hudTimerRef.current !== null) {
        window.clearTimeout(hudTimerRef.current);
      }
      if (durationMs > 0) {
        hudTimerRef.current = window.setTimeout(() => {
          setCenterHud(null);
        }, durationMs);
      }
    },
    [],
  );

  const destroySession = useCallback(() => {
    sessionRef.current?.destroy();
    sessionRef.current = null;
  }, []);

  const startPlaybackLoad = useCallback(
    async (
      targetRouteId: string | null,
      targetEpisode: number,
      resumeTimeSec: number,
      mode: "prepare" | "switch" | "fallback",
      failedRouteId?: string,
    ) => {
      const seq = ++loadSeqRef.current;
      destroySession();

      const chosenRoute =
        routes.find((r) => r.route_id === targetRouteId) || routes[0] || null;
      if (!chosenRoute) {
        setMachineState("FATAL_ERROR");
        setFatalErrorCode("ERR_NO_AVAILABLE_ROUTE");
        return;
      }

      setRouteId(chosenRoute.route_id);
      routeIdRef.current = chosenRoute.route_id;
      onRouteChanged(chosenRoute.route_id);
      setEpisode(targetEpisode);
      episodeRef.current = targetEpisode;
      onEpisodeChanged(targetEpisode);
      setPlaying(false);

      if (mode === "switch" || mode === "fallback") {
        setMachineState("SOURCE_SWITCHING");
        setPrepText(`无缝切至：${chosenRoute.short_name}`);
      } else {
        setMachineState("PREPARING");
        setPrepText("正在解析站点线路...");
      }

      const stageHintTimer = window.setTimeout(() => {
        if (loadSeqRef.current === seq && machineStateRef.current === "PREPARING") {
          setPrepText("正在获取播放直链 / 流地址...");
        }
      }, 420);

      try {
        const info = await fetchPlayInfo({
          itemId: detail.id,
          routeId: chosenRoute.route_id,
          episode: targetEpisode,
        });
        window.clearTimeout(stageHintTimer);
        if (loadSeqRef.current !== seq) return;

        setPlayInfo(info);
        onPlayInfoChanged(info);
        if (info.route_id !== chosenRoute.route_id) {
          setRouteId(info.route_id);
          routeIdRef.current = info.route_id;
          onRouteChanged(info.route_id);
        }

        const epMeta = chosenRoute.episodes.find((e) => e.num === targetEpisode);
        if (epMeta?.duration) {
          setDuration(epMeta.duration);
        }

        const videoEl = videoRef.current;
        if (!videoEl) return;

        const handleFailure = (code: string) => {
          if (loadSeqRef.current !== seq) return;
          const badRouteId = info.route_id || chosenRoute.route_id;
          const badSourceId = info.source_id || chosenRoute.source_id;
          failedRoutesRef.current.add(badRouteId);
          void reportSourceFailure(badSourceId).catch(() => undefined);

          const nextRoute = routes.find(
            (r) => r.route_id !== badRouteId && !failedRoutesRef.current.has(r.route_id),
          );
          if (nextRoute) {
            const exactPos = Math.max(0, videoEl.currentTime || currentTimeRef.current);
            setMachineState("FALLBACK");
            setFallbackBar({
              nextName: nextRoute.short_name,
              undoRouteId: badRouteId,
            });
            if (snackTimerRef.current !== null) window.clearTimeout(snackTimerRef.current);
            snackTimerRef.current = window.setTimeout(() => setFallbackBar(null), 3500);
            void startPlaybackLoad(nextRoute.route_id, targetEpisode, exactPos, "fallback", badRouteId);
          } else {
            destroySession();
            setPlaying(false);
            setMachineState("FATAL_ERROR");
            setFatalErrorCode(code);
          }
        };

        const session = await attachPlaybackSource(videoEl, {
          url: info.media_url,
          format: info.format,
          initialTime: resumeTimeSec,
          playbackRate: speedRef.current,
          autoPlay: true,
          isCancelled: () => loadSeqRef.current !== seq,
          onPlaying: () => {
            if (loadSeqRef.current !== seq) return;
            setMachineState("PLAYING");
            setPlaying(true);
            resetOsdTimer();
            persistProgress(true);
          },
          onPause: () => {
            if (loadSeqRef.current !== seq) return;
            setPlaying(false);
            clearOsdTimer();
            persistProgress(true);
          },
          onBufferingChange: (buffering) => {
            if (loadSeqRef.current !== seq) return;
            if (buffering && machineStateRef.current === "PLAYING") {
              setMachineState("BUFFERING");
            } else if (!buffering && machineStateRef.current === "BUFFERING") {
              setMachineState("PLAYING");
            }
          },
          onBandwidthKbps: (kbps) => {
            if (loadSeqRef.current === seq) setBandwidthKbps(kbps);
          },
          onTimeUpdate: (cur, dur) => {
            if (loadSeqRef.current !== seq) return;
            setCurrentTime(cur);
            if (dur > 0) setDuration(dur);
            persistProgress(false);
          },
          onDurationChange: (dur) => {
            if (loadSeqRef.current === seq && dur > 0) setDuration(dur);
          },
          onEnded: () => {
            if (loadSeqRef.current !== seq) return;
            persistProgress(true);
            if (targetEpisode < chosenRoute.episodes.length) {
              void startPlaybackLoad(chosenRoute.route_id, targetEpisode + 1, 0, "prepare");
            } else {
              setPlaying(false);
            }
          },
          onAudioTracks: (tracks) => {
            if (loadSeqRef.current !== seq) return;
            const merged = { ...info, audio_tracks: tracks };
            setPlayInfo(merged);
            onPlayInfoChanged(merged);
          },
          onFatalError: handleFailure,
        });

        if (loadSeqRef.current !== seq) {
          session.destroy();
          return;
        }
        sessionRef.current = session;
      } catch (err) {
        window.clearTimeout(stageHintTimer);
        if (loadSeqRef.current !== seq) return;
        const badRouteId = chosenRoute.route_id;
        failedRoutesRef.current.add(badRouteId);
        void reportSourceFailure(chosenRoute.source_id).catch(() => undefined);

        const nextRoute = routes.find(
          (r) => r.route_id !== badRouteId && !failedRoutesRef.current.has(r.route_id),
        );
        if (nextRoute && badRouteId !== failedRouteId) {
          setMachineState("FALLBACK");
          setFallbackBar({
            nextName: nextRoute.short_name,
            undoRouteId: badRouteId,
          });
          if (snackTimerRef.current !== null) window.clearTimeout(snackTimerRef.current);
          snackTimerRef.current = window.setTimeout(() => setFallbackBar(null), 3500);
          void startPlaybackLoad(nextRoute.route_id, targetEpisode, resumeTimeSec, "fallback", badRouteId);
        } else {
          setPlaying(false);
          setMachineState("FATAL_ERROR");
          setFatalErrorCode(
            err instanceof ApiError ? `ERR_HTTP_${err.status}` : "ERR_NETWORK_RESOLVE",
          );
        }
      }
    },
    [
      clearOsdTimer,
      destroySession,
      detail.id,
      onEpisodeChanged,
      onPlayInfoChanged,
      onRouteChanged,
      persistProgress,
      resetOsdTimer,
      routes,
    ],
  );

  // Start initial playback when opened
  useEffect(() => {
    if (!open) return;
    failedRoutesRef.current.clear();
    setFallbackBar(null);
    setLocked(false);
    setOsdVisible(true);
    setCurrentTime(initialPositionSec);
    void startPlaybackLoad(initialRouteId, initialEpisode, initialPositionSec, "prepare");

    return () => {
      loadSeqRef.current += 1;
      clearOsdTimer();
      destroySession();
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open, detail.id]);

  // Handle commands dispatched from ContextDrawer (switch route, switch episode, audio track)
  useEffect(() => {
    if (!open || !externalCommand) return;
    if (externalCommand.type === "switchRoute") {
      const nextId = String(externalCommand.value);
      const exactTs = videoRef.current?.currentTime ?? currentTimeRef.current;
      failedRoutesRef.current.delete(nextId);
      void startPlaybackLoad(nextId, episodeRef.current, exactTs, "switch");
    } else if (externalCommand.type === "switchEpisode") {
      const epNum = Number(externalCommand.value);
      setCurrentTime(0);
      void startPlaybackLoad(routeIdRef.current, epNum, 0, "prepare");
    } else if (externalCommand.type === "audioTrack") {
      sessionRef.current?.setAudioTrack(Number(externalCommand.value));
    }
  }, [externalCommand, open, startPlaybackLoad]);

  // Sync video volume & playbackRate
  useEffect(() => {
    const video = videoRef.current;
    if (!video) return;
    video.volume = Math.max(0, Math.min(1, volume));
  }, [volume]);

  useEffect(() => {
    const video = videoRef.current;
    if (!video) return;
    video.playbackRate = speed;
  }, [speed]);

  useEffect(() => {
    const onFsChange = () => {
      const isFs = Boolean(document.fullscreenElement);
      setFullscreen(isFs);
      onFullscreenChange(isFs);
    };
    document.addEventListener("fullscreenchange", onFsChange);
    return () => document.removeEventListener("fullscreenchange", onFsChange);
  }, [onFullscreenChange]);

  useEffect(() => {
    if (drawerOpen) {
      clearOsdTimer();
    } else if (playing) {
      resetOsdTimer();
    }
  }, [drawerOpen, playing, clearOsdTimer, resetOsdTimer]);

  // Mobile Stage Gestures (Left brightness avoids 16px edge back gesture)
  useEffect(() => {
    const stage = stageRef.current;
    if (!stage || !open) return;

    let startX = 0;
    let startY = 0;
    let startTime = 0;
    let mode: "seek" | "bright" | "vol" | null = null;
    let startVal = 0;
    let moved = false;
    let longPressing = false;
    let savedSpeed = 1.0;
    let longPressTimer: number | null = null;
    let lastTapAt = 0;
    let lastTapX = 0;
    let latestSeekTarget = 0;

    const onPointerDown = (e: PointerEvent) => {
      if ((e.target as HTMLElement).closest("button, input")) return;
      if (lockedRef.current) {
        setLockDimmed(false);
        if (lockDimTimerRef.current !== null) window.clearTimeout(lockDimTimerRef.current);
        lockDimTimerRef.current = window.setTimeout(() => setLockDimmed(true), 3000);
        return;
      }
      startX = e.clientX;
      startY = e.clientY;
      startTime = performance.now();
      mode = null;
      moved = false;
      longPressing = false;
      longPressTimer = window.setTimeout(() => {
        if (!moved && playingRef.current && machineStateRef.current === "PLAYING") {
          longPressing = true;
          savedSpeed = speedRef.current;
          setSpeed(2.0);
          setSpeedPill(true);
          clearOsdTimer();
        }
      }, 500);
    };

    const onPointerMove = (e: PointerEvent) => {
      if (!startTime || lockedRef.current || longPressing) return;
      const dx = e.clientX - startX;
      const dy = e.clientY - startY;
      const rect = stage.getBoundingClientRect();
      if (!mode) {
        if (Math.abs(dx) > 20 && Math.abs(dx) > 2.0 * Math.abs(dy)) {
          mode = "seek";
          moved = true;
          if (longPressTimer !== null) window.clearTimeout(longPressTimer);
          startVal = videoRef.current?.currentTime ?? currentTimeRef.current;
          latestSeekTarget = startVal;
          setScrubbing(true);
          clearOsdTimer();
        } else if (Math.abs(dy) > 15 && Math.abs(dy) > 1.5 * Math.abs(dx)) {
          const localX = startX - rect.left;
          const relX = localX / Math.max(1, rect.width);
          // Left brightness strictly skips 16px system edge gesture zone
          if (localX >= 16 && relX <= 0.4) {
            mode = "bright";
            startVal = brightness;
          } else if (relX >= 0.6 && localX <= rect.width - 16) {
            mode = "vol";
            startVal = volume;
          }
          if (mode) {
            moved = true;
            if (longPressTimer !== null) window.clearTimeout(longPressTimer);
            clearOsdTimer();
          }
        }
      }

      if (mode === "seek") {
        const dur = Math.max(1, durationRef.current);
        latestSeekTarget = Math.max(0, Math.min(dur, startVal + (dx / Math.max(1, rect.width)) * 180));
        setScrubTarget(latestSeekTarget);
        const diff = Math.round(latestSeekTarget - startVal);
        showTransientCenterHud(
          `${formatDuration(latestSeekTarget)} / ${formatDuration(dur)}`,
          `${diff >= 0 ? "+" : "-"}${formatDuration(Math.abs(diff))}`,
          0,
        );
      } else if (mode === "bright") {
        const nextB = Math.max(0.15, Math.min(1, startVal - dy / 180));
        setBrightness(nextB);
        setVertHud({ side: "left", pct: Math.round(nextB * 100) });
      } else if (mode === "vol") {
        const nextV = Math.max(0, Math.min(1, startVal - dy / 180));
        setVolume(nextV);
        setVertHud({ side: "right", pct: Math.round(nextV * 100) });
      }
    };

    const finishPointer = (e: PointerEvent) => {
      if (longPressTimer !== null) window.clearTimeout(longPressTimer);
      if ((e.target as HTMLElement)?.closest("button, input") && !mode && !longPressing) {
        startTime = 0;
        return;
      }
      if (longPressing) {
        setSpeed(savedSpeed);
        setSpeedPill(false);
        resetOsdTimer();
        startTime = 0;
        return;
      }
      if (mode === "seek") {
        setScrubbing(false);
        if (videoRef.current) {
          videoRef.current.currentTime = latestSeekTarget;
        }
        setCurrentTime(latestSeekTarget);
        persistProgress(true);
        window.setTimeout(() => setCenterHud(null), 600);
        resetOsdTimer();
      } else if (mode === "bright" || mode === "vol") {
        window.setTimeout(() => setVertHud(null), 600);
        resetOsdTimer();
      } else if (startTime && !moved && !lockedRef.current) {
        const now = performance.now();
        const rect = stage.getBoundingClientRect();
        const relX = (e.clientX - rect.left) / Math.max(1, rect.width);
        if (now - lastTapAt <= 300 && Math.abs(e.clientX - lastTapX) <= 30) {
          lastTapAt = 0;
          const video = videoRef.current;
          if (video) {
            if (relX < 0.3) {
              const next = Math.max(0, video.currentTime - 10);
              video.currentTime = next;
              setCurrentTime(next);
              showTransientCenterHud("« -10s");
            } else if (relX > 0.7) {
              const next = Math.min(durationRef.current, video.currentTime + 10);
              video.currentTime = next;
              setCurrentTime(next);
              showTransientCenterHud("+10s »");
            } else {
              if (video.paused) {
                void video.play().catch(() => undefined);
                showTransientCenterHud("继续播放");
              } else {
                video.pause();
                showTransientCenterHud("已暂停");
              }
            }
          }
        } else {
          lastTapAt = now;
          lastTapX = e.clientX;
          if (osdVisibleRef.current) {
            setOsdVisible(false);
            clearOsdTimer();
          } else {
            showOsd();
          }
        }
      }
      startTime = 0;
      mode = null;
    };

    stage.addEventListener("pointerdown", onPointerDown);
    stage.addEventListener("pointermove", onPointerMove);
    stage.addEventListener("pointerup", finishPointer);
    stage.addEventListener("pointercancel", finishPointer);

    return () => {
      if (longPressTimer !== null) window.clearTimeout(longPressTimer);
      stage.removeEventListener("pointerdown", onPointerDown);
      stage.removeEventListener("pointermove", onPointerMove);
      stage.removeEventListener("pointerup", finishPointer);
      stage.removeEventListener("pointercancel", finishPointer);
    };
  }, [brightness, clearOsdTimer, open, persistProgress, resetOsdTimer, showOsd, showTransientCenterHud, volume]);

  if (!open) return null;

  const togglePlay = () => {
    const video = videoRef.current;
    if (!video || machineState === "FATAL_ERROR") return;
    if (video.paused) {
      void video.play().catch(() => undefined);
    } else {
      video.pause();
    }
  };

  const toggleFullscreen = () => {
    const stage = stageRef.current;
    if (!stage) return;
    if (fullscreen) {
      setFullscreen(false);
      onFullscreenChange(false);
      if (document.fullscreenElement) {
        void document.exitFullscreen().catch(() => undefined);
      }
    } else {
      setFullscreen(true);
      onFullscreenChange(true);
      if (stage.requestFullscreen) {
        void stage.requestFullscreen().catch(() => undefined);
      }
    }
  };

  const togglePip = async () => {
    const video = videoRef.current;
    if (!video) return;
    try {
      if (document.pictureInPictureElement) {
        await document.exitPictureInPicture();
      } else if (video.requestPictureInPicture) {
        await video.requestPictureInPicture();
      } else {
        onToast("当前浏览器不支持画中画");
      }
    } catch {
      onToast("画中画暂不可用");
    }
  };

  const handleClose = () => {
    persistProgress(true);
    if (document.fullscreenElement) {
      void document.exitFullscreen().catch(() => undefined);
    }
    onFullscreenChange(false);
    destroySession();
    onClose();
  };

  const displayTime = scrubbing ? scrubTarget : currentTime;
  const pct = Math.max(0, Math.min(100, (displayTime / Math.max(1, duration)) * 100));
  const epLabel = (activeRoute?.episodes.length || detail.episodes_count) > 1 ? ` · 第 ${episode} 集` : "";
  const aspectClass =
    aspect === "填充"
      ? "aspect-fill"
      : aspect === "16:9"
        ? "aspect-16-9"
        : aspect === "4:3"
          ? "aspect-4-3"
          : "";

  return (
    <div className="subview subview-player" role="dialog" aria-modal="true" aria-label="播放器">
      <div ref={stageRef} className={`player-stage${fullscreen ? " is-fullscreen" : ""}`}>
        <video ref={videoRef} className={`player-video ${aspectClass}`} playsInline />

        <div
          className="player-brightness-veil"
          style={{ opacity: (1 - brightness) * 0.72 }}
        />

        {machineState === "PREPARING" && (
          <div className="state-overlay preparing">
            <button
              type="button"
              className="prep-switch-pill"
              onClick={() => onOpenDrawer("routes")}
            >
              换源
            </button>
            <div className="spinner" />
            <div className="prep-stage-title">{prepText}</div>
            <div className="mono prep-stage-sub">
              {activeRoute?.short_name || "默认线路"} ·{" "}
              {activeRoute?.provider === "alist" ? "DIRECT 302" : "STREAM PROXY"}
            </div>
          </div>
        )}

        {machineState === "SOURCE_SWITCHING" && (
          <div className="state-overlay switching">
            <div className="spinner" />
            <div className="prep-stage-title">{prepText}</div>
            <div className="mono tnum prep-stage-sub">
              保留 {formatDuration(currentTime)} 续播
            </div>
          </div>
        )}

        {machineState === "BUFFERING" && (
          <div className="state-overlay buffering">
            <div className="spinner" />
            <div className="mono tnum prep-stage-title">
              {bandwidthKbps > 0 ? `${bandwidthKbps} KB/s` : "缓冲中..."}
            </div>
          </div>
        )}

        {machineState === "FATAL_ERROR" && (
          <div className="state-overlay fatal">
            <div className="fatal-card">
              <div className="fatal-title">全部线路均无法起播</div>
              <div className="mono prep-stage-sub">{fatalErrorCode}</div>
              <div className="fatal-actions">
                <button
                  type="button"
                  className="btn-primary fatal-btn"
                  onClick={() => {
                    failedRoutesRef.current.clear();
                    void onDiagnoseAndRetry().then(() => {
                      void startPlaybackLoad(routeId, episode, currentTime, "prepare");
                    });
                  }}
                >
                  重新诊断
                </button>
                <button
                  type="button"
                  className="btn-secondary fatal-btn"
                  onClick={() => {
                    handleClose();
                    onSearchOtherSources(detail.title);
                  }}
                >
                  搜其他源
                </button>
              </div>
            </div>
          </div>
        )}

        {centerHud && (
          <div className="center-hud">
            <div className="center-hud-main tnum">{centerHud.main}</div>
            {centerHud.delta && <div className="center-hud-delta tnum">{centerHud.delta}</div>}
          </div>
        )}

        {speedPill && <div className="speed-pill-hud">▶▶ 2.0X 极速播放中</div>}

        {vertHud && (
          <div className={`vert-hud ${vertHud.side}`}>
            <div className="vert-bar-track">
              <div className="vert-bar-fill" style={{ height: `${vertHud.pct}%` }} />
            </div>
            <span className="tnum vert-hud-pct">{vertHud.pct}%</span>
          </div>
        )}

        {(osdVisible || locked) && (
          <button
            type="button"
            className={`lock-btn${locked && lockDimmed ? " dimmed" : ""}`}
            title={locked ? "解锁" : "锁屏"}
            aria-label={locked ? "解锁" : "锁屏"}
            onClick={() => {
              const next = !locked;
              setLocked(next);
              lockedRef.current = next;
              setLockDimmed(false);
              if (lockDimTimerRef.current !== null) window.clearTimeout(lockDimTimerRef.current);
              if (next) {
                setOsdVisible(false);
                lockDimTimerRef.current = window.setTimeout(() => setLockDimmed(true), 3000);
              } else {
                setOsdVisible(true);
                resetOsdTimer();
              }
              onToast(next ? "屏幕已锁定" : "已解除锁屏");
            }}
          >
            <LockIcon locked={locked} />
          </button>
        )}

        {fallbackBar && (
          <div className="fallback-snackbar">
            <span>已降级至 {fallbackBar.nextName}</span>
            <button
              type="button"
              className="snack-act"
              onClick={() => {
                const undo = fallbackBar.undoRouteId;
                setFallbackBar(null);
                failedRoutesRef.current.delete(undo);
                void startPlaybackLoad(undo, episode, currentTime, "switch");
              }}
            >
              撤销
            </button>
            <button
              type="button"
              className="snack-act"
              onClick={() => {
                setFallbackBar(null);
                onOpenDrawer("routes");
              }}
            >
              换源
            </button>
          </div>
        )}

        <div className={`player-osd${!osdVisible || locked ? " osd-hidden" : ""}`}>
          <div className="osd-top">
            <div className="osd-top-left">
              <button
                type="button"
                className="osd-btn"
                aria-label="退出播放"
                onClick={handleClose}
              >
                <BackIcon />
              </button>
              <div className="osd-title">
                {detail.title}
                {epLabel}
              </div>
            </div>
            <div className="osd-group">
              <button
                type="button"
                className="osd-btn"
                title="投屏"
                aria-label="投屏"
                onClick={() => onOpenDrawer("cast")}
              >
                <CastIcon />
              </button>
              <button
                type="button"
                className={`osd-btn${isFavorite ? " fav-on" : ""}`}
                title="收藏"
                aria-label="收藏"
                onClick={onToggleFavorite}
              >
                <BookmarkIcon />
              </button>
              <button
                type="button"
                className="osd-btn"
                title="设置"
                aria-label="解码与设置"
                onClick={() => onOpenDrawer("settings")}
              >
                <SettingsGearIcon />
              </button>
            </div>
          </div>

          <div className="osd-bottom">
            <div className="seek-row">
              <span className="seek-time tnum">{formatDuration(displayTime)}</span>
              <div className="seek-track-wrap">
                {scrubbing && (
                  <div
                    className="scrub-preview"
                    style={{ left: `${Math.max(12, Math.min(88, scrubPct))}%` }}
                  >
                    <div className="scrub-preview-frame">
                      <PosterArtwork item={detail} widescreen widthHint={360} />
                    </div>
                    <div className="scrub-preview-time tnum">
                      {formatDuration(scrubTarget)}
                    </div>
                  </div>
                )}
                <input
                  type="range"
                  className="seek-input"
                  min={0}
                  max={100}
                  step={0.1}
                  value={pct.toFixed(1)}
                  aria-label="播放进度"
                  style={{
                    background: `linear-gradient(to right, var(--accent) ${pct.toFixed(1)}%, rgba(255,255,255,0.28) ${pct.toFixed(1)}%)`,
                  }}
                  onChange={(e) => {
                    const p = Number(e.target.value);
                    const target = (p / 100) * duration;
                    setScrubbing(true);
                    setScrubPct(p);
                    setScrubTarget(target);
                    clearOsdTimer();
                  }}
                  onPointerUp={() => {
                    if (!scrubbing) return;
                    setScrubbing(false);
                    if (videoRef.current) videoRef.current.currentTime = scrubTarget;
                    setCurrentTime(scrubTarget);
                    persistProgress(true);
                    resetOsdTimer();
                  }}
                  onTouchEnd={() => {
                    if (!scrubbing) return;
                    setScrubbing(false);
                    if (videoRef.current) videoRef.current.currentTime = scrubTarget;
                    setCurrentTime(scrubTarget);
                    persistProgress(true);
                    resetOsdTimer();
                  }}
                />
              </div>
              <span className="seek-time seek-time-end tnum">{formatDuration(duration)}</span>
            </div>

            <div className="osd-controls">
              <div className="osd-group">
                <button
                  type="button"
                  className="osd-btn"
                  aria-label="播放或暂停"
                  onClick={togglePlay}
                >
                  {playing ? <PauseSolidIcon /> : <PlaySolidIcon className="ico" />}
                </button>
                {(activeRoute?.episodes.length || 1) > 1 && (
                  <button
                    type="button"
                    className="osd-btn"
                    title="下一集"
                    aria-label="下一集"
                    onClick={() => {
                      const total = activeRoute?.episodes.length || 1;
                      if (episode < total) {
                        setCurrentTime(0);
                        void startPlaybackLoad(routeId, episode + 1, 0, "prepare");
                      } else {
                        onToast("已是最后一集");
                      }
                    }}
                  >
                    <NextEpIcon />
                  </button>
                )}
                <button
                  type="button"
                  className="osd-pill-btn tnum"
                  onClick={() => {
                    const next = SPEEDS[(SPEEDS.indexOf(speed) + 1) % SPEEDS.length];
                    setSpeed(next);
                    onToast(`倍速 ${next}x`);
                    resetOsdTimer();
                  }}
                >
                  {speed}x
                </button>
              </div>

              <div className="osd-center-label">
                {detail.title}
                {epLabel}
              </div>

              <div className="osd-group right">
                <button
                  type="button"
                  className="osd-pill-btn"
                  onClick={() => onOpenDrawer("subtitles")}
                >
                  字幕
                </button>
                {(activeRoute?.episodes.length || 1) > 1 && (
                  <button
                    type="button"
                    className="osd-pill-btn"
                    onClick={() => onOpenDrawer("episodes")}
                  >
                    选集
                  </button>
                )}
                <button
                  type="button"
                  className="osd-pill-btn"
                  onClick={() => onOpenDrawer("routes")}
                >
                  {activeRoute?.short_name || "线路"}
                </button>
                <button
                  type="button"
                  className="osd-btn"
                  title="画中画"
                  aria-label="画中画"
                  onClick={() => void togglePip()}
                >
                  <PipIcon />
                </button>
                <button
                  type="button"
                  className="osd-btn"
                  title="全屏"
                  aria-label="全屏"
                  onClick={toggleFullscreen}
                >
                  <FullscreenIcon active={fullscreen} />
                </button>
              </div>
            </div>
          </div>
        </div>
      </div>

      <div className="player-below">
        <div className="player-below-head">
          <div className="player-below-info">
            <div className="player-below-title">
              {detail.title}
              {epLabel}
            </div>
            <div className="player-below-meta tnum">
              {detail.year} · {activeRoute ? activeRoute.short_name : "无线路"} · {decoder}
            </div>
          </div>
          <span className="pill-tag accent mono">
            {playInfo
              ? `${playInfo.play_mode.toUpperCase()} · ${playInfo.format.toUpperCase()}`
              : "READY"}
          </span>
        </div>

        {activeRoute && activeRoute.episodes.length > 1 ? (
          <div>
            <div className="sec-head">
              <span className="sec-title">选集</span>
              <span className="tnum sec-sub">
                第 {episode} / {activeRoute.episodes.length} 集
              </span>
            </div>
            <div className="ep-grid-5">
              {activeRoute.episodes.slice(0, 15).map((ep) => (
                <button
                  key={ep.episode_id}
                  type="button"
                  className={`ep-cell tnum${ep.num === episode ? " active" : ""}`}
                  onClick={() => {
                    setCurrentTime(0);
                    void startPlaybackLoad(routeId, ep.num, 0, "prepare");
                  }}
                >
                  {ep.num}
                </button>
              ))}
            </div>
          </div>
        ) : (
          <p className="synopsis">{detail.synopsis || "暂无剧情简介。"}</p>
        )}
      </div>
    </div>
  );
}
