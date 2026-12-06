type HlsConstructor = typeof import("hls.js").default;

let hlsEnginePromise: Promise<HlsConstructor> | null = null;

export type PlaybackSource = {
  url: string;
  format?: string | null;
  initialTime?: number;
  playbackRate?: number;
  autoPlay?: boolean;
  isCancelled?: () => boolean;
  onPlaying?: () => void;
  onPause?: () => void;
  onBufferingChange?: (buffering: boolean) => void;
  onBandwidthKbps?: (kbps: number) => void;
  onTimeUpdate?: (currentTime: number, duration: number) => void;
  onDurationChange?: (duration: number) => void;
  onEnded?: () => void;
  onAudioTracks?: (tracks: string[]) => void;
  onFatalError?: (errorCode: string) => void;
};

export type PlaybackSession = {
  destroy: () => void;
  getAudioTracks: () => string[];
  setAudioTrack: (index: number) => void;
};

export function preloadHlsEngine(): Promise<HlsConstructor> {
  hlsEnginePromise ??= import("hls.js").then(({ default: Hls }) => Hls);
  return hlsEnginePromise;
}

export function isHlsPlayback(url: string, format?: string | null): boolean {
  const fmt = (format || "").toLowerCase();
  if (fmt === "hls" || fmt === "m3u8") return true;
  if (/\.m3u8(?:$|[?#])/i.test(url)) return true;
  return false;
}

function mapMediaErrorCode(media: HTMLMediaElement): string {
  const err = media.error;
  if (!err) return "ERR_MEDIA_UNKNOWN";
  switch (err.code) {
    case MediaError.MEDIA_ERR_ABORTED:
      return "ERR_MEDIA_ABORTED";
    case MediaError.MEDIA_ERR_NETWORK:
      return "ERR_MEDIA_NETWORK";
    case MediaError.MEDIA_ERR_DECODE:
      return "ERR_MEDIA_DECODE";
    case MediaError.MEDIA_ERR_SRC_NOT_SUPPORTED:
      return "ERR_MEDIA_SRC_NOT_SUPPORTED";
    default:
      return `ERR_MEDIA_${err.code}`;
  }
}

function clearMedia(media: HTMLMediaElement): void {
  media.pause();
  media.removeAttribute("src");
  media.load();
}

export async function attachPlaybackSource(
  media: HTMLVideoElement,
  source: PlaybackSource,
): Promise<PlaybackSession> {
  let destroyed = false;
  let mediaRecoveryAttempted = false;
  let networkRetryAttempted = false;
  let hls: import("hls.js").default | null = null;
  let pendingSeekTime =
    typeof source.initialTime === "number" && source.initialTime > 0.25
      ? source.initialTime
      : 0;

  const formatHls = isHlsPlayback(source.url, source.format);

  const applyInitialSeek = () => {
    if (destroyed || pendingSeekTime <= 0.25) return;
    const target = pendingSeekTime;
    pendingSeekTime = 0;
    try {
      const maxSeek =
        Number.isFinite(media.duration) && media.duration > 1
          ? Math.max(0, media.duration - 0.5)
          : target;
      const clamped = Math.min(target, maxSeek);
      if (Math.abs(media.currentTime - clamped) > 0.35) {
        media.currentTime = clamped;
      }
    } catch {
      // ignore seek failure before seekable range ready
    }
  };

  const onLoadedMetadata = () => {
    if (destroyed) return;
    applyInitialSeek();
    if (source.playbackRate && source.playbackRate > 0) {
      media.playbackRate = source.playbackRate;
    }
    if (Number.isFinite(media.duration) && media.duration > 0) {
      source.onDurationChange?.(media.duration);
    }
    if (source.autoPlay !== false) {
      void media.play().catch(() => undefined);
    }
  };

  const onCanPlay = () => {
    if (destroyed) return;
    applyInitialSeek();
    source.onBufferingChange?.(false);
  };

  const onPlaying = () => {
    if (destroyed) return;
    source.onBufferingChange?.(false);
    source.onPlaying?.();
  };

  const onPause = () => {
    if (destroyed) return;
    source.onPause?.();
  };

  const onWaiting = () => {
    if (destroyed) return;
    source.onBufferingChange?.(true);
  };

  const onTimeUpdate = () => {
    if (destroyed) return;
    const dur = Number.isFinite(media.duration) ? media.duration : 0;
    source.onTimeUpdate?.(media.currentTime || 0, dur);
  };

  const onDurationChange = () => {
    if (destroyed) return;
    if (Number.isFinite(media.duration) && media.duration > 0) {
      source.onDurationChange?.(media.duration);
    }
  };

  const onEnded = () => {
    if (destroyed) return;
    source.onEnded?.();
  };

  const onMediaError = () => {
    if (destroyed) return;
    // When hls.js is active it handles recovery & fatal emission on its own
    if (hls) return;
    source.onFatalError?.(mapMediaErrorCode(media));
  };

  media.addEventListener("loadedmetadata", onLoadedMetadata);
  media.addEventListener("canplay", onCanPlay);
  media.addEventListener("playing", onPlaying);
  media.addEventListener("pause", onPause);
  media.addEventListener("waiting", onWaiting);
  media.addEventListener("stalled", onWaiting);
  media.addEventListener("timeupdate", onTimeUpdate);
  media.addEventListener("durationchange", onDurationChange);
  media.addEventListener("ended", onEnded);
  media.addEventListener("error", onMediaError);

  const destroy = () => {
    if (destroyed) return;
    destroyed = true;
    media.removeEventListener("loadedmetadata", onLoadedMetadata);
    media.removeEventListener("canplay", onCanPlay);
    media.removeEventListener("playing", onPlaying);
    media.removeEventListener("pause", onPause);
    media.removeEventListener("waiting", onWaiting);
    media.removeEventListener("stalled", onWaiting);
    media.removeEventListener("timeupdate", onTimeUpdate);
    media.removeEventListener("durationchange", onDurationChange);
    media.removeEventListener("ended", onEnded);
    media.removeEventListener("error", onMediaError);
    hls?.destroy();
    hls = null;
    clearMedia(media);
  };

  media.preload = "auto";
  if (formatHls) {
    const Hls = await preloadHlsEngine();
    if (destroyed || source.isCancelled?.()) {
      destroy();
      return {
        destroy: () => undefined,
        getAudioTracks: () => [],
        setAudioTrack: () => undefined,
      };
    }
    if (Hls.isSupported()) {
      hls = new Hls({
        enableWorker: true,
        capLevelToPlayerSize: true,
        maxBufferLength: 30,
        maxMaxBufferLength: 60,
        backBufferLength: 30,
        startFragPrefetch: true,
        startPosition: pendingSeekTime > 0.25 ? pendingSeekTime : -1,
      });

      hls.on(Hls.Events.MANIFEST_PARSED, () => {
        if (destroyed || !hls) return;
        const tracks = hls.audioTracks.map(
          (t, idx) => t.name || t.lang || `音轨 ${idx + 1}`,
        );
        if (tracks.length > 0) {
          source.onAudioTracks?.(tracks);
        }
        if (source.autoPlay !== false) {
          void media.play().catch(() => undefined);
        }
      });

      hls.on(Hls.Events.FRAG_LOADED, (_, data) => {
        if (destroyed) return;
        const stats = data.frag?.stats;
        if (stats && stats.total > 0) {
          const ms = Math.max(1, (stats.loading?.end ?? 0) - (stats.loading?.start ?? 0));
          const kbps = Math.round(stats.total / ms);
          if (Number.isFinite(kbps) && kbps > 0) {
            source.onBandwidthKbps?.(kbps);
          }
        }
      });

      hls.on(Hls.Events.ERROR, (_, data) => {
        if (!data.fatal || destroyed) return;
        if (data.type === Hls.ErrorTypes.MEDIA_ERROR && !mediaRecoveryAttempted) {
          mediaRecoveryAttempted = true;
          hls?.recoverMediaError();
          return;
        }
        if (data.type === Hls.ErrorTypes.NETWORK_ERROR && !networkRetryAttempted) {
          networkRetryAttempted = true;
          hls?.startLoad();
          return;
        }
        const statusCode = data.response?.code;
        const detailCode = statusCode
          ? `ERR_HLS_HTTP_${statusCode}`
          : `ERR_HLS_${String(data.details || data.type || "FATAL").toUpperCase()}`;
        source.onFatalError?.(detailCode);
      });

      hls.loadSource(source.url);
      hls.attachMedia(media);
    } else {
      media.src = source.url;
      media.load();
    }
  } else {
    media.src = source.url;
    media.load();
  }

  return {
    destroy,
    getAudioTracks: () =>
      hls ? hls.audioTracks.map((t, idx) => t.name || t.lang || `音轨 ${idx + 1}`) : [],
    setAudioTrack: (index: number) => {
      if (hls && index >= 0 && index < hls.audioTracks.length) {
        hls.audioTrack = index;
      }
    },
  };
}
