export type ThemeMode = "dark" | "light";
export type MainTab = "catalog" | "favorites" | "search" | "settings";
export type SortMode = "hot" | "rating" | "year";
export type QualityFilter = "全部" | "4K";
export type SourceFilter = "all" | "alist" | "tvbox";
export type MediaProvider = "alist" | "openlist" | "tvbox" | "html";
export type CircuitState = "CLOSED" | "OPEN" | "HALF-OPEN";
export type HealthLevel = "excellent" | "good" | "warn" | "error";

export type SourceBadge = {
  provider: "alist" | "tvbox";
  label: string;
};

export type MediaItem = {
  id: string;
  title: string;
  en: string;
  category: string;
  year: number;
  rating: number;
  hot: number;
  region: string;
  quality_tag: string;
  episodes_count: number;
  duration: number;
  tags: string[];
  poster_url: string;
  backdrop_url: string;
  palette: [string, string, string];
  source_badges: SourceBadge[];
  routes_count: number;
};

export type EpisodeItem = {
  episode_id: string;
  num: number;
  name: string;
  title: string;
  duration: number;
};

export type MediaRoute = {
  route_id: string;
  source_id: string;
  provider: MediaProvider;
  name: string;
  short_name: string;
  protocol: string;
  quality: string;
  latency: number;
  circuit: CircuitState;
  health: HealthLevel;
  is_default: boolean;
  episodes: EpisodeItem[];
};

export type MediaDetail = MediaItem & {
  director: string;
  cast: string;
  synopsis: string;
  routes: MediaRoute[];
};

export type FallbackRouteRef = {
  route_id: string;
  name: string;
  provider: string;
};

export type SubtitleTrack = {
  title: string;
  url?: string;
};

export type PlayInfo = {
  item_id: string;
  route_id: string;
  source_id: string;
  episode: number;
  play_mode: "direct" | "proxy";
  media_url: string;
  format: string;
  playback_headers: Record<string, string>;
  subtitles: SubtitleTrack[];
  audio_tracks: string[];
  fallback_chain: FallbackRouteRef[];
};

export type FavoriteRecord = {
  item_id: string;
  title: string;
  poster_url: string;
  category: string;
  year: number | null;
  rating: number;
  quality_tag: string;
  meta: Partial<MediaItem>;
  created_at: number;
};

export type WatchHistoryRecord = {
  item_id: string;
  title: string;
  poster_url: string;
  category: string;
  episode: number;
  episodes_count: number;
  position_sec: number;
  duration_sec: number;
  route_id: string | null;
  meta: Partial<MediaItem>;
  updated_at: number;
};

export type MediaSourceItem = {
  id: string;
  name: string;
  provider: MediaProvider;
  protocol: string;
  baseUrl: string;
  rootPath: string;
  rootPaths: string[];
  excludedPaths: string[];
  section: "feed" | "asmr" | "movie" | "drama";
  scanMode: string;
  anonymous: boolean;
  usernameConfigured: boolean;
  tokenConfigured: boolean;
  quality: string;
  latencyMs: number | null;
  circuitState: CircuitState;
  failCount: number;
  cooldownUntil: number | null;
  health: HealthLevel;
  enabled: boolean;
  videos: number;
  bytes: number;
};

export type SourceSavePayload = {
  name: string;
  provider: MediaProvider;
  baseUrl: string;
  rootPath: string;
  rootPaths: string[];
  section: "feed" | "asmr" | "movie" | "drama";
  anonymous: boolean;
  token: string;
  quality: string;
  enabled: boolean;
};

export type PreflightResult = {
  ok: boolean;
  status_code: number;
  latency_ms: number;
  protocol: string;
  detail: string;
};

export type PlayerMachineState =
  | "PREPARING"
  | "BUFFERING"
  | "PLAYING"
  | "SOURCE_SWITCHING"
  | "FALLBACK"
  | "FATAL_ERROR";

export type DrawerMode =
  | "sortFilter"
  | "decoderPicker"
  | "routes"
  | "episodes"
  | "subtitles"
  | "cast"
  | "settings";

export type AspectMode = "适应" | "填充" | "16:9" | "4:3";
export type DecoderPreference = "Web 原生 / HLS.js" | "Media3 (EXO)" | "软件兼容解码";
