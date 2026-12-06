import type { DecoderPreference, MediaSourceItem, ThemeMode } from "../types/media";
import {
  ChevronRightIcon,
  EditIcon,
  LogoutIcon,
  MoonIcon,
  PingIcon,
  PlusIcon,
  SunIcon,
  TrashIcon,
} from "./Icons";

type Props = {
  theme: ThemeMode;
  decoder: DecoderPreference;
  sources: MediaSourceItem[];
  pinging: boolean;
  onThemeChange: (theme: ThemeMode) => void;
  onOpenDecoderPicker: () => void;
  onPingAllSources: () => void;
  onAddSource: () => void;
  onEditSource: (src: MediaSourceItem) => void;
  onToggleSource: (src: MediaSourceItem) => void;
  onDeleteSource: (src: MediaSourceItem) => void;
  onLogout: () => void;
};

export function SettingsTab({
  theme,
  decoder,
  sources,
  pinging,
  onThemeChange,
  onOpenDecoderPicker,
  onPingAllSources,
  onAddSource,
  onEditSource,
  onToggleSource,
  onDeleteSource,
  onLogout,
}: Props) {
  const enabledCount = sources.filter((s) => s.enabled).length;

  return (
    <section aria-label="设置">
      <header className="topbar">
        <span className="topbar-title">设置</span>
        <div className="topbar-right">
          <button
            type="button"
            className="icon-btn"
            title="退出登录"
            aria-label="退出登录"
            onClick={onLogout}
          >
            <LogoutIcon />
          </button>
        </div>
      </header>

      <div className="page-body page-body-settings">
        <div className="settings-group">
          <div className="settings-group-title">
            <span>外观与播放</span>
          </div>
          <div className="flat-list">
            <div className="flat-row">
              <div className="row-info">
                <div className="row-title">主题</div>
                <div className="row-sub">深色 / 浅色模式</div>
              </div>
              <div className="segmented" role="radiogroup" aria-label="主题切换">
                <button
                  type="button"
                  className={`seg-btn${theme === "dark" ? " active" : ""}`}
                  title="深色模式"
                  aria-label="深色模式"
                  onClick={() => onThemeChange("dark")}
                >
                  <MoonIcon />
                </button>
                <button
                  type="button"
                  className={`seg-btn${theme === "light" ? " active" : ""}`}
                  title="浅色模式"
                  aria-label="浅色模式"
                  onClick={() => onThemeChange("light")}
                >
                  <SunIcon />
                </button>
              </div>
            </div>

            <button
              type="button"
              className="flat-row flat-row-btn"
              aria-label="切换解码内核"
              onClick={onOpenDecoderPicker}
            >
              <div className="row-info">
                <div className="row-title">解码内核</div>
                <div className="row-sub">{decoder}</div>
              </div>
              <ChevronRightIcon />
            </button>
          </div>
        </div>

        <div className="settings-group">
          <div className="settings-group-title">
            <span>资源库</span>
            <div className="settings-group-actions">
              <button
                type="button"
                className="icon-btn"
                title="全源测速"
                aria-label="全源测速"
                disabled={pinging}
                onClick={onPingAllSources}
              >
                <PingIcon />
              </button>
              <button
                type="button"
                className="icon-btn"
                title="新增资源源"
                aria-label="新增资源源"
                onClick={onAddSource}
              >
                <PlusIcon />
              </button>
            </div>
          </div>

          <div className="sources-summary tnum">
            {sources.length} 个源 · {enabledCount} 个已启用
          </div>

          {sources.length === 0 ? (
            <div className="empty-state empty-state-compact">
              <div>尚未配置资源库</div>
              <p>点击右上角 + 接入 AList 或 TVBox 源。</p>
            </div>
          ) : (
            <div className="flat-list">
              {sources.map((s) => {
                const isAlist = s.provider === "alist" || s.provider === "openlist";
                const dotCls =
                  !s.enabled
                    ? "off"
                    : s.circuitState === "OPEN"
                      ? "err"
                      : s.circuitState === "HALF-OPEN" || (s.latencyMs !== null && s.latencyMs > 120)
                        ? "warn"
                        : "";
                const statusLabel = !s.enabled
                  ? "停用"
                  : s.circuitState === "OPEN"
                    ? "已熔断"
                    : s.latencyMs !== null
                      ? `${s.latencyMs}ms`
                      : "待测速";
                return (
                  <div key={s.id} className="flat-row">
                    <div className="row-info">
                      <div className="row-title-row">
                        <span className={`dot ${dotCls}`} title={`熔断状态：${s.circuitState}`} />
                        <span className="row-title">{s.name}</span>
                        <span className={`pill-tag ${isAlist ? "ok" : "accent"}`}>
                          {isAlist ? "AList" : s.provider === "tvbox" ? "TVBox" : "HTML"}
                        </span>
                      </div>
                      <div className="row-sub tnum">
                        <span className="mono row-url-truncate">{s.baseUrl}</span>
                        <span>{statusLabel}</span>
                      </div>
                    </div>
                    <div className="row-actions">
                      <button
                        type="button"
                        className="switch"
                        role="switch"
                        aria-checked={s.enabled}
                        aria-label={`启停 ${s.name}`}
                        onClick={() => onToggleSource(s)}
                      />
                      <button
                        type="button"
                        className="icon-btn"
                        title="编辑"
                        aria-label={`编辑 ${s.name}`}
                        onClick={() => onEditSource(s)}
                      >
                        <EditIcon />
                      </button>
                      <button
                        type="button"
                        className="icon-btn danger"
                        title="删除"
                        aria-label={`删除 ${s.name}`}
                        onClick={() => onDeleteSource(s)}
                      >
                        <TrashIcon />
                      </button>
                    </div>
                  </div>
                );
              })}
            </div>
          )}
        </div>
      </div>
    </section>
  );
}
