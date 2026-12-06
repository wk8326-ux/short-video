import { useRef, useState } from "react";
import { ApiError, login } from "../api/client";
import { EyeIcon, LockIcon } from "./Icons";

type Props = {
  initialError?: string;
  onAuthenticated: () => void;
};

export function AuthGate({ initialError = "", onAuthenticated }: Props) {
  const [password, setPassword] = useState("");
  const [showPassword, setShowPassword] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState(initialError);
  const inputRef = useRef<HTMLInputElement>(null);

  const handleSubmit = async (e: React.FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    if (submitting) return;
    if (!password) {
      setError("请输入访问密码");
      inputRef.current?.focus();
      return;
    }
    setSubmitting(true);
    setError("");
    try {
      await login(password);
      onAuthenticated();
    } catch (err) {
      if (err instanceof ApiError) {
        if (err.status === 429) {
          const mins = Math.max(1, Math.ceil((err.retryAfterSeconds ?? 60) / 60));
          setError(`尝试次数过多，请在 ${mins} 分钟后重试`);
        } else if (err.status === 401) {
          setError("密码不正确");
        } else {
          setError(err.message);
        }
      } else {
        setError("暂时无法连接服务器");
      }
      inputRef.current?.focus();
      inputRef.current?.select();
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <main className="auth-gate">
      <section className="auth-card" aria-labelledby="auth-title">
        <div className="auth-brand-row">
          <span className="auth-brand-icon" aria-hidden="true">
            <LockIcon locked className="ico ico-sm" />
          </span>
          <span id="auth-title">继续上次播放</span>
        </div>
        <p className="auth-subtitle">输入站点访问密码以连接 AList 与 TVBox 双轨片库。</p>
        <form onSubmit={handleSubmit} className="form-field" noValidate>
          <label className="form-label" htmlFor="auth-password">
            访问密码
          </label>
          <div className="auth-input-wrap">
            <input
              ref={inputRef}
              id="auth-password"
              type={showPassword ? "text" : "password"}
              className="form-input"
              placeholder="请输入访问密码"
              autoComplete="current-password"
              value={password}
              onChange={(e) => setPassword(e.target.value)}
              disabled={submitting}
            />
            <button
              type="button"
              className="auth-eye-btn"
              onClick={() => setShowPassword((prev) => !prev)}
              aria-label={showPassword ? "隐藏密码" : "显示密码"}
            >
              <EyeIcon off={showPassword} />
            </button>
          </div>
          {error && (
            <div className="auth-error" role="alert">
              {error}
            </div>
          )}
          <button type="submit" className="btn-primary" disabled={submitting}>
            {submitting ? "正在验证..." : "进入片库"}
          </button>
        </form>
      </section>
    </main>
  );
}
