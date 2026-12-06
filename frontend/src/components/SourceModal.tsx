import { useEffect, useRef, useState } from "react";
import {
  ApiError,
  createSource,
  importSourcesJson,
  preflightSource,
  updateSource,
} from "../api/client";
import type { MediaProvider, MediaSourceItem, PreflightResult } from "../types/media";
import { CloseIcon, DownloadIcon, UploadIcon } from "./Icons";

type Props = {
  open: boolean;
  editingSource: MediaSourceItem | null;
  onClose: () => void;
  onSaved: (message: string) => void;
  onToast: (message: string) => void;
};

export function SourceModal({
  open,
  editingSource,
  onClose,
  onSaved,
  onToast,
}: Props) {
  const [sourceType, setSourceType] = useState<"alist" | "tvbox">("alist");
  const [name, setName] = useState("");
  const [baseUrl, setBaseUrl] = useState("");
  const [rootPath, setRootPath] = useState("/media");
  const [token, setToken] = useState("");
  const [quality, setQuality] = useState("4K 原画");
  const [saving, setSaving] = useState(false);
  const [preflighting, setPreflighting] = useState(false);
  const [preflight, setPreflight] = useState<PreflightResult | null>(null);
  const fileInputRef = useRef<HTMLInputElement>(null);

  useEffect(() => {
    if (!open) return;
    setPreflight(null);
    if (editingSource) {
      const isAlist = editingSource.provider === "alist" || editingSource.provider === "openlist";
      setSourceType(isAlist ? "alist" : "tvbox");
      setName(editingSource.name);
      setBaseUrl(editingSource.baseUrl);
      setRootPath(editingSource.rootPath || "/media");
      setToken("");
      setQuality(editingSource.quality || (isAlist ? "4K 原画" : "1080P"));
    } else {
      setSourceType("alist");
      setName("");
      setBaseUrl("");
      setRootPath("/media");
      setToken("");
      setQuality("4K 原画");
    }
  }, [open, editingSource]);

  if (!open) return null;

  const isAlist = sourceType === "alist";

  const handlePreflight = async () => {
    const trimmedUrl = baseUrl.trim();
    if (!/^https?:\/\//i.test(trimmedUrl)) {
      setPreflight({
        ok: false,
        status_code: 422,
        latency_ms: 0,
        protocol: isAlist ? "AList" : "TVBox",
        detail: "预检失败：请输入有效的 http(s):// 地址",
      });
      return;
    }
    setPreflighting(true);
    setPreflight({
      ok: true,
      status_code: 0,
      latency_ms: 0,
      protocol: isAlist ? "AList" : "TVBox",
      detail: "正在执行连通性与协议预检...",
    });
    try {
      const res = await preflightSource({
        provider: isAlist ? (editingSource?.provider === "openlist" ? "openlist" : "alist") : "tvbox",
        baseUrl: trimmedUrl,
        rootPath: rootPath.trim() || "/",
        token: token.trim(),
        anonymous: !token.trim(),
      });
      setPreflight(res);
    } catch (err) {
      setPreflight({
        ok: false,
        status_code: 502,
        latency_ms: 0,
        protocol: isAlist ? "AList" : "TVBox",
        detail: err instanceof ApiError ? err.message : "预检请求失败",
      });
    } finally {
      setPreflighting(false);
    }
  };

  const handleSubmit = async (e: React.FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    const cleanName = name.trim();
    const cleanUrl = baseUrl.trim();
    if (!cleanName || !/^https?:\/\//i.test(cleanUrl)) {
      onToast("请填写有效名称与 http(s):// 地址");
      return;
    }
    const provider: MediaProvider = isAlist
      ? editingSource?.provider === "openlist"
        ? "openlist"
        : "alist"
      : "tvbox";
    const cleanRoot = isAlist ? rootPath.trim() || "/" : "/";
    const payload = {
      name: cleanName,
      provider,
      baseUrl: cleanUrl,
      rootPath: cleanRoot,
      rootPaths: [cleanRoot],
      section: editingSource?.section ?? ("movie" as const),
      anonymous: isAlist ? !token.trim() && !(editingSource?.tokenConfigured ?? false) : true,
      token: isAlist ? token.trim() : "",
      quality: isAlist ? "4K 原画" : quality,
      enabled: editingSource?.enabled ?? true,
    };
    setSaving(true);
    try {
      if (editingSource) {
        await updateSource(editingSource.id, payload);
        onSaved(`已更新「${cleanName}」`);
      } else {
        await createSource(payload);
        onSaved(`已新增「${cleanName}」`);
      }
    } catch (err) {
      onToast(err instanceof ApiError ? err.message : "保存资源源失败");
    } finally {
      setSaving(false);
    }
  };

  const handleImportFile = (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    e.target.value = "";
    if (!file) return;
    const reader = new FileReader();
    reader.onload = async () => {
      try {
        const parsed = JSON.parse(String(reader.result || "{}"));
        const res = await importSourcesJson(parsed);
        onSaved(`已导入 ${res.imported} 个资源源`);
      } catch (err) {
        onToast(err instanceof ApiError ? err.message : "配置文件格式无效或导入失败");
      }
    };
    reader.readAsText(file);
  };

  const handleExportTvbox = () => {
    if (!editingSource) return;
    // Sanitize: never export credentials
    const sanitized = {
      name: editingSource.name,
      provider: editingSource.provider,
      baseUrl: editingSource.baseUrl,
      quality: editingSource.quality,
      token: "",
    };
    const blob = new Blob([JSON.stringify({ version: "v6", source: sanitized }, null, 2)], {
      type: "application/json",
    });
    const url = URL.createObjectURL(blob);
    const a = document.createElement("a");
    const safeName = editingSource.name.replace(/[^a-zA-Z0-9\u4e00-\u9fa5_-]+/g, "_");
    a.href = url;
    a.download = `tvbox-${safeName}.json`;
    a.click();
    URL.revokeObjectURL(url);
    onToast(`已导出「${editingSource.name}」配置 JSON（已脱敏）`);
  };

  return (
    <div
      className="drawer-backdrop"
      role="dialog"
      aria-modal="true"
      aria-label="资源配置"
      onClick={(e) => {
        if (e.target === e.currentTarget) onClose();
      }}
    >
      <div className="drawer-sheet drawer-sheet-tall">
        <div className="sheet-head">
          <span className="sheet-title">{editingSource ? "编辑资源" : "新增资源"}</span>
          <button type="button" className="icon-btn" aria-label="关闭" onClick={onClose}>
            <CloseIcon />
          </button>
        </div>

        <form onSubmit={handleSubmit}>
          <div className="sheet-body">
            <div className="form-field">
              <span className="form-label">资源类型</span>
              <div className="segmented segmented-start">
                <button
                  type="button"
                  className={`seg-btn${isAlist ? " active" : ""}`}
                  onClick={() => setSourceType("alist")}
                >
                  AList
                </button>
                <button
                  type="button"
                  className={`seg-btn${!isAlist ? " active" : ""}`}
                  onClick={() => setSourceType("tvbox")}
                >
                  TVBox
                </button>
              </div>
            </div>

            <div className="form-field">
              <label className="form-label" htmlFor="srcName">
                名称
              </label>
              <input
                id="srcName"
                className="form-input"
                type="text"
                placeholder="例如：自建 AL 盘 / 量子资源"
                required
                value={name}
                onChange={(e) => setName(e.target.value)}
              />
            </div>

            <div className="form-field">
              <label className="form-label" htmlFor="srcUrl">
                {isAlist ? "AList 服务器地址" : "TVBox 订阅 JSON / CMS 地址"}
              </label>
              <input
                id="srcUrl"
                className="form-input"
                type="url"
                placeholder={isAlist ? "https://alist.example.com" : "https://sub.example.com/tvbox.json"}
                required
                value={baseUrl}
                onChange={(e) => setBaseUrl(e.target.value)}
              />
            </div>

            {isAlist ? (
              <>
                <div className="form-field">
                  <label className="form-label" htmlFor="srcPath">
                    根目录路径
                  </label>
                  <input
                    id="srcPath"
                    className="form-input"
                    type="text"
                    value={rootPath}
                    onChange={(e) => setRootPath(e.target.value)}
                  />
                </div>
                <div className="form-field">
                  <label className="form-label" htmlFor="srcToken">
                    Token（可选{editingSource?.tokenConfigured ? " · 已配置，留空保持不变" : ""}）
                  </label>
                  <input
                    id="srcToken"
                    className="form-input"
                    type="password"
                    placeholder={editingSource?.tokenConfigured ? "已安全保存在服务端" : "留空为匿名访问"}
                    value={token}
                    onChange={(e) => setToken(e.target.value)}
                  />
                </div>
              </>
            ) : (
              <div className="form-field">
                <label className="form-label" htmlFor="srcQuality">
                  首选清晰度
                </label>
                <select
                  id="srcQuality"
                  className="form-input"
                  value={quality}
                  onChange={(e) => setQuality(e.target.value)}
                >
                  <option value="4K 原画">4K 原画</option>
                  <option value="1080P">1080P 蓝光</option>
                  <option value="自动">自动适配</option>
                </select>
              </div>
            )}

            {preflight && (
              <div
                className={`preflight-box ${
                  preflight.status_code === 0 ? "loading" : preflight.ok ? "ok" : "err"
                }`}
              >
                {preflight.detail}
              </div>
            )}

            {!editingSource && (
              <div className="modal-inline-row">
                <span className="modal-inline-note">已有配置文件？</span>
                <input
                  ref={fileInputRef}
                  type="file"
                  accept=".json,application/json"
                  className="hidden"
                  onChange={handleImportFile}
                />
                <button
                  type="button"
                  className="btn-ghost btn-ghost-accent-plain"
                  onClick={() => fileInputRef.current?.click()}
                >
                  <UploadIcon />
                  <span>导入 JSON</span>
                </button>
              </div>
            )}

            {editingSource && !isAlist && (
              <div className="modal-inline-row">
                <span className="modal-inline-note">导出当前 TVBox 订阅配置</span>
                <button
                  type="button"
                  className="btn-ghost btn-ghost-accent-plain"
                  onClick={handleExportTvbox}
                >
                  <DownloadIcon />
                  <span>导出 JSON</span>
                </button>
              </div>
            )}
          </div>

          <div className="sheet-foot">
            <button
              type="button"
              className="btn-secondary"
              disabled={preflighting || saving}
              onClick={handlePreflight}
            >
              {preflighting ? "预检中..." : "预检"}
            </button>
            <button type="button" className="btn-secondary" onClick={onClose}>
              取消
            </button>
            <button type="submit" className="btn-primary" disabled={saving}>
              {saving ? "保存中..." : "保存"}
            </button>
          </div>
        </form>
      </div>
    </div>
  );
}
