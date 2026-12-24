import { useCallback, useEffect, useState } from 'react';
import { AlertTriangle, Check, Info, Loader2, X } from 'lucide-react';
import { api, ApiError, setUnauthorizedHandler } from './api/client';
import type { AuthStatus, NoteDetail } from './api/types';
import { AuthScreen } from './components/auth/AuthScreen';
import { DevicesView } from './components/devices/DevicesView';
import { SetupGuideView, type SettingsAnchor } from './components/guide/SetupGuideView';
import { TopBar, type ActiveTab } from './components/layout/TopBar';
import { NotesVault } from './components/notes/NotesVault';
import { UploadNoteModal } from './components/notes/UploadNoteModal';
import { SettingsView } from './components/settings/SettingsView';
import { useServerOverview } from './hooks/useServerOverview';
import { useTheme } from './hooks/useTheme';
import { useToast } from './hooks/useToast';

function readTabFromHash(): ActiveTab {
  const hash = window.location.hash.replace(/^#\/?/, '').split('/')[0];
  if (hash === 'devices' || hash === 'settings' || hash === 'notes' || hash === 'guide') {
    return hash;
  }
  if (hash === 'start') {
    return 'guide';
  }
  return 'notes';
}

export function App() {
  const { theme, toggleTheme } = useTheme();
  const { toasts, push: pushToast, dismiss: dismissToast } = useToast();

  const [authStatus, setAuthStatus] = useState<AuthStatus | null>(null);
  const [bootError, setBootError] = useState<string | null>(null);

  const [activeTab, setActiveTab] = useState<ActiveTab>(readTabFromHash);
  const [uploadOpen, setUploadOpen] = useState(false);
  const [createdNoteSignal, setCreatedNoteSignal] = useState<NoteDetail | null>(null);
  const [settingsFocusAnchor, setSettingsFocusAnchor] = useState<SettingsAnchor | null>(null);
  const [openCreateDeviceSignal, setOpenCreateDeviceSignal] = useState(false);

  const isAuthenticated = Boolean(authStatus?.authenticated);
  const overview = useServerOverview(isAuthenticated);

  const checkAuth = useCallback(async () => {
    setBootError(null);
    try {
      const status = await api.getAuthStatus();
      setAuthStatus(status);
    } catch (err) {
      setBootError(
        err instanceof ApiError
          ? err.message
          : 'Не удалось связаться с сервером KungurAI.',
      );
    }
  }, []);

  useEffect(() => {
    void checkAuth();
  }, [checkAuth]);

  useEffect(() => {
    setUnauthorizedHandler(() => {
      setAuthStatus((prev) => ({
        initialized: prev?.initialized ?? true,
        authenticated: false,
        username: null,
      }));
    });
    return () => setUnauthorizedHandler(null);
  }, []);

  useEffect(() => {
    const onHashChange = () => setActiveTab(readTabFromHash());
    window.addEventListener('hashchange', onHashChange);
    return () => window.removeEventListener('hashchange', onHashChange);
  }, []);

  function handleSelectTab(tab: ActiveTab) {
    setActiveTab(tab);
    const nextHash = `#/${tab}`;
    if (window.location.hash !== nextHash) {
      window.history.replaceState(null, '', nextHash);
    }
  }

  function handleOpenSettings(anchor?: SettingsAnchor) {
    setSettingsFocusAnchor(anchor ?? null);
    handleSelectTab('settings');
  }

  function handleOpenDevices(openCreateModal = false) {
    if (openCreateModal) {
      setOpenCreateDeviceSignal(true);
    }
    handleSelectTab('devices');
  }

  async function handleLogout() {
    try {
      await api.logout();
    } catch {
      // Clear local state regardless
    }
    setAuthStatus({ initialized: true, authenticated: false, username: null });
    pushToast('Вы вышли из аккаунта', 'info');
  }

  function handleNoteCreated(note: NoteDetail) {
    setUploadOpen(false);
    setCreatedNoteSignal(note);
    handleSelectTab('notes');
    void overview.refresh();
    pushToast('Заметка принята и поставлена в очередь', 'success');
  }

  // Boot loading / error states
  if (!authStatus && !bootError) {
    return (
      <div className="flex min-h-screen flex-col items-center justify-center bg-paper text-xs text-ink-secondary">
        <Loader2 className="mb-3 h-6 w-6 animate-spin text-accent" />
        <span>Подключаемся к KungurAI…</span>
      </div>
    );
  }

  if (bootError && !authStatus) {
    return (
      <div className="flex min-h-screen items-center justify-center bg-paper px-4">
        <div className="w-full max-w-sm rounded-[28px] bg-subtle p-7 text-center">
          <div className="mx-auto mb-3.5 flex h-12 w-12 items-center justify-center rounded-full bg-danger-soft text-danger">
            <AlertTriangle className="h-5 w-5" />
          </div>
          <h1 className="text-lg font-semibold text-ink">Сервер недоступен</h1>
          <p className="mt-1.5 text-xs leading-relaxed text-ink-secondary">{bootError}</p>
          <button
            type="button"
            onClick={() => void checkAuth()}
            className="mt-5 inline-flex h-11 items-center justify-center rounded-full bg-accent px-6 text-xs font-medium text-accent-ink transition hover:bg-accent-hover"
          >
            Повторить проверку
          </button>
        </div>
      </div>
    );
  }

  if (authStatus && !authStatus.authenticated) {
    return (
      <AuthScreen
        initialized={authStatus.initialized}
        theme={theme}
        onToggleTheme={toggleTheme}
        onAuthenticated={(username) => {
          setAuthStatus({ initialized: true, authenticated: true, username });
        }}
      />
    );
  }

  return (
    <div className="min-h-screen bg-paper text-ink">
      <TopBar
        activeTab={activeTab}
        onSelectTab={handleSelectTab}
        username={authStatus?.username ?? null}
        theme={theme}
        onToggleTheme={toggleTheme}
        onNewNote={() => setUploadOpen(true)}
        onLogout={() => void handleLogout()}
        showGuideBadge={overview.needsSetup}
      />

      {activeTab === 'notes' && (
        <NotesVault
          createdNoteSignal={createdNoteSignal}
          onConsumeCreatedNote={() => setCreatedNoteSignal(null)}
          onOpenUpload={() => setUploadOpen(true)}
          onOpenGuide={() => handleSelectTab('guide')}
          onNotesChanged={() => void overview.refresh()}
          onToast={pushToast}
        />
      )}

      {activeTab === 'guide' && (
        <SetupGuideView
          overview={overview}
          onOpenSettings={handleOpenSettings}
          onOpenDevices={handleOpenDevices}
          onOpenUpload={() => setUploadOpen(true)}
          onToast={pushToast}
        />
      )}

      {activeTab === 'devices' && (
        <DevicesView
          overview={overview}
          openCreateSignal={openCreateDeviceSignal}
          onConsumeOpenCreate={() => setOpenCreateDeviceSignal(false)}
          onDevicesChanged={() => void overview.refresh()}
          onToast={pushToast}
        />
      )}

      {activeTab === 'settings' && (
        <SettingsView
          focusAnchor={settingsFocusAnchor}
          onConsumeFocusAnchor={() => setSettingsFocusAnchor(null)}
          onSettingsSaved={() => void overview.refresh()}
          onToast={pushToast}
        />
      )}

      <UploadNoteModal
        open={uploadOpen}
        onClose={() => setUploadOpen(false)}
        onCreated={handleNoteCreated}
      />

      {/* Material 3 Toast stack — positioned above mobile bottom nav */}
      {toasts.length > 0 && (
        <div
          aria-live="polite"
          className="pointer-events-none fixed bottom-22 right-4 z-50 flex flex-col gap-2 md:bottom-5"
        >
          {toasts.map((toast) => (
            <div
              key={toast.id}
              className={`pointer-events-auto flex items-center gap-2.5 rounded-full px-4 py-2.5 text-xs shadow-lg backdrop-blur-md ${
                toast.tone === 'error'
                  ? 'bg-danger-soft text-danger'
                  : toast.tone === 'success'
                    ? 'bg-accent text-accent-ink'
                    : 'bg-surface text-ink ring-1 ring-line'
              }`}
            >
              {toast.tone === 'error' && <AlertTriangle className="h-4 w-4 shrink-0" />}
              {toast.tone === 'success' && <Check className="h-4 w-4 shrink-0" />}
              {toast.tone === 'info' && <Info className="h-4 w-4 shrink-0 text-accent" />}
              <span className="font-medium">{toast.message}</span>
              <button
                type="button"
                onClick={() => dismissToast(toast.id)}
                aria-label="Скрыть уведомление"
                className="ml-0.5 rounded-full p-0.5 opacity-75 transition hover:opacity-100"
              >
                <X className="h-3.5 w-3.5" />
              </button>
            </div>
          ))}
        </div>
      )}
    </div>
  );
}

export default App;
