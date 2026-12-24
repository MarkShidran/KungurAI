import { useState, type FormEvent } from 'react';
import {
  AlertTriangle,
  ArrowRight,
  AudioLines,
  Loader2,
  Lock,
  Moon,
  ShieldCheck,
  Sun,
  User,
} from 'lucide-react';
import { api, ApiError } from '../../api/client';
import type { Theme } from '../../hooks/useTheme';

interface AuthScreenProps {
  initialized: boolean;
  theme: Theme;
  onToggleTheme: () => void;
  onAuthenticated: (username: string) => void;
}

export function AuthScreen({
  initialized,
  theme,
  onToggleTheme,
  onAuthenticated,
}: AuthScreenProps) {
  const [username, setUsername] = useState(initialized ? '' : 'owner');
  const [password, setPassword] = useState('');
  const [confirmPassword, setConfirmPassword] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);

  const isSetup = !initialized;

  async function handleSubmit(e: FormEvent) {
    e.preventDefault();
    setError(null);

    const trimmedUser = username.trim();
    if (!trimmedUser) {
      setError('Укажите имя пользователя.');
      return;
    }

    if (isSetup) {
      if (password.length < 8) {
        setError('Пароль должен содержать минимум 8 символов.');
        return;
      }
      if (password !== confirmPassword) {
        setError('Пароли не совпадают.');
        return;
      }
    } else if (!password) {
      setError('Введите пароль.');
      return;
    }

    setSubmitting(true);
    try {
      const res = isSetup
        ? await api.setup(trimmedUser, password)
        : await api.login(trimmedUser, password);
      onAuthenticated(res.username ?? trimmedUser);
    } catch (err) {
      if (err instanceof ApiError) {
        if (err.status === 401) {
          setError('Неверное имя пользователя или пароль.');
        } else if (err.status === 409) {
          setError('Аккаунт владельца уже создан. Обновите страницу для входа.');
        } else {
          setError(err.message);
        }
      } else {
        setError('Не удалось выполнить запрос. Проверьте соединение с сервером.');
      }
    } finally {
      setSubmitting(false);
    }
  }

  return (
    <div className="relative flex min-h-screen flex-col items-center justify-center bg-paper px-4 py-10">
      <button
        type="button"
        onClick={onToggleTheme}
        aria-label={theme === 'light' ? 'Включить тёмную тему' : 'Включить светлую тему'}
        className="absolute right-5 top-5 flex h-10 w-10 items-center justify-center rounded-full bg-subtle text-ink-secondary transition hover:bg-hover hover:text-ink"
      >
        {theme === 'light' ? <Moon className="h-4 w-4" /> : <Sun className="h-4 w-4" />}
      </button>

      <div className="w-full max-w-[430px] space-y-4">
        <div className="px-1">
          <div className="m3-kicker">KUNGURAI CLOUD</div>
        </div>

        {/* Hero welcome header */}
        <div className="rounded-[28px] bg-accent-soft p-6 text-on-primary-container">
          <span className="inline-flex items-center gap-1.5 rounded-full bg-surface px-3.5 py-1.5 text-xs font-medium text-ink">
            <AudioLines className="h-3.5 w-3.5 text-accent" />
            <span>{isSetup ? 'Первый запуск' : 'Личное облако'}</span>
          </span>
          <h1 className="mt-4 text-[26px] font-semibold leading-tight tracking-tight">
            {isSetup ? 'Создай аккаунт владельца' : 'Вход в KungurAI'}
          </h1>
          <p className="mt-2 text-sm leading-relaxed opacity-85">
            {isSetup
              ? 'Учётная запись хранится на твоём сервере и защищает заметки, устройства и ключи провайдеров.'
              : 'Голосовые заметки с Capsule, расшифровки, задачи и настройки твоего сервера.'}
          </p>
        </div>

        {/* Form surface card */}
        <div className="rounded-[28px] bg-subtle p-6">
          {error && (
            <div className="mb-4 flex items-start gap-2.5 rounded-[18px] bg-danger-soft px-4 py-3 text-xs font-medium text-danger">
              <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0" />
              <span>{error}</span>
            </div>
          )}

          <form onSubmit={handleSubmit} className="space-y-4">
            <div className="space-y-1.5">
              <label
                htmlFor="auth-username"
                className="inline-flex items-center gap-1.5 text-xs font-semibold text-ink"
              >
                <User className="h-3.5 w-3.5 text-ink-secondary" />
                <span>Имя пользователя</span>
              </label>
              <input
                id="auth-username"
                type="text"
                value={username}
                onChange={(e) => setUsername(e.target.value)}
                autoComplete="username"
                autoFocus
                placeholder="owner"
                className="w-full rounded-[14px] border border-line-strong bg-surface px-4 py-3 text-sm text-ink placeholder:text-ink-muted focus:border-accent focus:outline-none focus:ring-2 focus:ring-accent/20"
              />
            </div>

            <div className="space-y-1.5">
              <label
                htmlFor="auth-password"
                className="inline-flex items-center gap-1.5 text-xs font-semibold text-ink"
              >
                <Lock className="h-3.5 w-3.5 text-ink-secondary" />
                <span>Пароль</span>
              </label>
              <input
                id="auth-password"
                type="password"
                value={password}
                onChange={(e) => setPassword(e.target.value)}
                autoComplete={isSetup ? 'new-password' : 'current-password'}
                placeholder={isSetup ? 'Минимум 8 символов' : '••••••••'}
                className="w-full rounded-[14px] border border-line-strong bg-surface px-4 py-3 text-sm text-ink placeholder:text-ink-muted focus:border-accent focus:outline-none focus:ring-2 focus:ring-accent/20"
              />
            </div>

            {isSetup && (
              <div className="space-y-1.5">
                <label
                  htmlFor="auth-password-confirm"
                  className="inline-flex items-center gap-1.5 text-xs font-semibold text-ink"
                >
                  <Lock className="h-3.5 w-3.5 text-ink-secondary" />
                  <span>Повторите пароль</span>
                </label>
                <input
                  id="auth-password-confirm"
                  type="password"
                  value={confirmPassword}
                  onChange={(e) => setConfirmPassword(e.target.value)}
                  autoComplete="new-password"
                  placeholder="Повторите пароль"
                  className="w-full rounded-[14px] border border-line-strong bg-surface px-4 py-3 text-sm text-ink placeholder:text-ink-muted focus:border-accent focus:outline-none focus:ring-2 focus:ring-accent/20"
                />
              </div>
            )}

            <button
              type="submit"
              disabled={submitting}
              className="mt-2 inline-flex h-12 w-full items-center justify-center gap-2 rounded-full bg-accent px-6 text-sm font-medium text-accent-ink transition hover:bg-accent-hover disabled:opacity-60"
            >
              {submitting ? (
                <>
                  <Loader2 className="h-4 w-4 animate-spin" />
                  <span>{isSetup ? 'Создаём аккаунт…' : 'Выполняем вход…'}</span>
                </>
              ) : (
                <>
                  <span>{isSetup ? 'Создать и войти' : 'Войти'}</span>
                  <ArrowRight className="h-4 w-4" />
                </>
              )}
            </button>
          </form>

          {isSetup && (
            <div className="mt-4 flex items-center gap-2 rounded-[16px] bg-surface px-3.5 py-2.5 text-xs text-ink-secondary">
              <ShieldCheck className="h-4 w-4 shrink-0 text-accent" />
              <span>Сессия защищена HttpOnly cookie и CSRF-проверкой.</span>
            </div>
          )}
        </div>
      </div>
    </div>
  );
}
