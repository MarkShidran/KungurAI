import {
  AudioLines,
  Compass,
  Cpu,
  LogOut,
  Moon,
  Plus,
  Settings,
  Sun,
} from 'lucide-react';
import type { Theme } from '../../hooks/useTheme';

export type ActiveTab = 'notes' | 'guide' | 'devices' | 'settings';

interface TopBarProps {
  activeTab: ActiveTab;
  onSelectTab: (tab: ActiveTab) => void;
  username: string | null;
  theme: Theme;
  onToggleTheme: () => void;
  onNewNote: () => void;
  onLogout: () => void;
  showGuideBadge?: boolean;
}

const NAV_ITEMS: Array<{
  id: ActiveTab;
  label: string;
  mobileLabel: string;
  icon: typeof AudioLines;
}> = [
  { id: 'notes', label: 'Заметки', mobileLabel: 'Заметки', icon: AudioLines },
  { id: 'guide', label: 'Старт и гид', mobileLabel: 'Старт', icon: Compass },
  { id: 'devices', label: 'Устройства', mobileLabel: 'Устройства', icon: Cpu },
  { id: 'settings', label: 'Настройки', mobileLabel: 'Настройки', icon: Settings },
];

export function TopBar({
  activeTab,
  onSelectTab,
  username,
  theme,
  onToggleTheme,
  onNewNote,
  onLogout,
  showGuideBadge = false,
}: TopBarProps) {
  return (
    <>
      <header className="sticky top-0 z-30 bg-paper/92 backdrop-blur-md">
        <div className="mx-auto flex h-14 max-w-[1600px] items-center justify-between gap-3 px-4 md:h-16 md:px-6">
          {/* Brand — Android APK kicker aesthetic */}
          <button
            type="button"
            onClick={() => onSelectTab('notes')}
            className="flex items-center gap-2.5 rounded-full py-1 text-left transition hover:opacity-85"
          >
            <span className="flex h-8 w-8 items-center justify-center rounded-full bg-accent text-accent-ink">
              <AudioLines className="h-4 w-4" />
            </span>
            <span className="m3-kicker">KUNGURAI CLOUD</span>
          </button>

          {/* Desktop M3 tonal pill navigation */}
          <nav
            aria-label="Разделы"
            className="hidden items-center gap-1 rounded-full bg-subtle p-1 md:flex"
          >
            {NAV_ITEMS.map(({ id, label, icon: Icon }) => {
              const active = activeTab === id;
              return (
                <button
                  key={id}
                  type="button"
                  onClick={() => onSelectTab(id)}
                  className={`relative inline-flex items-center gap-2 rounded-full px-4 py-2 text-[13px] transition ${
                    active
                      ? 'bg-accent-soft font-semibold text-on-primary-container'
                      : 'font-medium text-ink-secondary hover:bg-hover/70 hover:text-ink'
                  }`}
                >
                  <Icon className="h-4 w-4 shrink-0" />
                  <span>{label}</span>
                  {id === 'guide' && showGuideBadge && !active && (
                    <span
                      aria-hidden="true"
                      className="h-2 w-2 rounded-full bg-accent"
                    />
                  )}
                </button>
              );
            })}
          </nav>

          {/* Right actions */}
          <div className="flex items-center gap-1.5 sm:gap-2">
            <button
              type="button"
              onClick={onNewNote}
              className="inline-flex h-9 items-center gap-1.5 rounded-full bg-accent px-4 text-xs font-medium text-accent-ink transition hover:bg-accent-hover md:h-10 md:px-4.5 md:text-[13px]"
            >
              <Plus className="h-4 w-4" />
              <span className="hidden sm:inline">Новая заметка</span>
              <span className="sm:hidden">Заметка</span>
            </button>

            <button
              type="button"
              onClick={onToggleTheme}
              title={theme === 'light' ? 'Тёмная тема' : 'Светлая тема'}
              aria-label={theme === 'light' ? 'Включить тёмную тему' : 'Включить светлую тему'}
              className="flex h-9 w-9 items-center justify-center rounded-full bg-subtle text-ink-secondary transition hover:bg-hover hover:text-ink md:h-10 md:w-10"
            >
              {theme === 'light' ? <Moon className="h-4 w-4" /> : <Sun className="h-4 w-4" />}
            </button>

            {username && (
              <span className="hidden max-w-[110px] truncate rounded-full bg-subtle px-3 py-1.5 text-xs font-medium text-ink-secondary xl:inline">
                {username}
              </span>
            )}

            <button
              type="button"
              onClick={onLogout}
              title="Выйти"
              aria-label="Выйти из аккаунта"
              className="flex h-9 w-9 items-center justify-center rounded-full bg-subtle text-ink-secondary transition hover:bg-hover hover:text-ink md:h-10 md:w-10"
            >
              <LogOut className="h-4 w-4" />
            </button>
          </div>
        </div>
      </header>

      {/* Mobile Material 3 Bottom Navigation Bar — matched with Android APK */}
      <nav
        aria-label="Мобильная навигация"
        className="fixed inset-x-0 bottom-0 z-40 bg-nav/96 px-2 pb-[max(0.5rem,env(safe-area-inset-bottom))] pt-2 backdrop-blur-md md:hidden"
      >
        <div className="mx-auto grid max-w-md grid-cols-4 gap-1">
          {NAV_ITEMS.map(({ id, mobileLabel, icon: Icon }) => {
            const active = activeTab === id;
            return (
              <button
                key={id}
                type="button"
                onClick={() => onSelectTab(id)}
                className="group flex flex-col items-center justify-center gap-1 py-0.5 text-center"
              >
                <span
                  className={`relative flex h-8 w-16 items-center justify-center rounded-full transition ${
                    active
                      ? 'bg-accent-soft text-on-primary-container'
                      : 'text-ink-secondary group-hover:bg-hover/60'
                  }`}
                >
                  <Icon className="h-[19px] w-[19px]" />
                  {id === 'guide' && showGuideBadge && !active && (
                    <span
                      aria-hidden="true"
                      className="absolute right-3.5 top-1.5 h-2 w-2 rounded-full bg-accent"
                    />
                  )}
                </span>
                <span
                  className={`text-[11px] leading-none ${
                    active ? 'font-semibold text-ink' : 'font-medium text-ink-secondary'
                  }`}
                >
                  {mobileLabel}
                </span>
              </button>
            );
          })}
        </div>
      </nav>
    </>
  );
}
