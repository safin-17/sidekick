import { useCallback, useEffect, useState } from 'react';
import { Activity, ShieldAlert } from 'lucide-react';
import { useSideKick } from './hooks/useSideKick';
import { SidebarNav } from './components/SidebarNav';
import { HeroConnectionCard } from './components/HeroConnectionCard';
import { VoiceCommandBar } from './components/VoiceCommandBar';
import { ActivityTimeline } from './components/ActivityTimeline';
import { QuickUtilities } from './components/QuickUtilities';
import { NotificationsPanel } from './components/NotificationsPanel';
import { SpotlightBar } from './components/SpotlightBar';
import { QrPairingModal } from './components/QrPairingModal';
import { QuickNoteModal } from './components/QuickNoteModal';
import { ClipboardPushModal } from './components/ClipboardPushModal';
import { ActivityPage, WidgetsRulesPage, SettingsPage } from './pages/SecondaryPages';
import type { NavTab } from './types';

declare global {
  interface Window {
    pywebview?: {
      api?: {
        toggle_fullscreen?: () => Promise<{ fullscreen: boolean }>;
        get_fullscreen?: () => Promise<{ fullscreen: boolean }>;
        hide_spotlight?: () => Promise<{ ok: boolean }>;
        show_main?: () => Promise<{ ok: boolean }>;
        open_external?: (url: string) => Promise<{ ok: boolean }>;
      };
    };
  }
}

export function App() {
  const {
    status,
    timeline,
    pinned,
    automations,
    notifications,
    clipboardItems,
    qr,
    toast,
    sendingCommand,
    killing,
    killSignal,
    voiceState,
    lastVoiceResult,
    showToast,
    sendCommand,
    fetchClipboardHistory,
    deleteClipboardItem,
    pushClipboard,
    sendQuickNote,
    deletePinned,
    createAutomation,
    toggleAutomation,
    deleteAutomation,
    runAutomation,
    deleteTimelineEvent,
    clearTimeline,
    approveCommand,
    cancelCommand,
    replyNotification,
    dismissNotification,
    triggerKillSwitch,
    updateSettings,
    saveSecrets,
    runDiagnosticsTest,
    rotateQrToken,
  } = useSideKick();

  const [activeTab, setActiveTab] = useState<NavTab>('home');
  const [qrOpen, setQrOpen] = useState(false);
  const [noteOpen, setNoteOpen] = useState(false);
  const [clipboardOpen, setClipboardOpen] = useState(false);

  const toggleFullscreen = useCallback(async () => {
    const api = window.pywebview?.api;
    if (api?.toggle_fullscreen) {
      try {
        await api.toggle_fullscreen();
        return;
      } catch {
        // Fallback below
      }
    }
    if (!document.fullscreenElement) {
      await document.documentElement.requestFullscreen?.().catch(() => {});
    } else {
      await document.exitFullscreen?.().catch(() => {});
    }
  }, []);

  // Global Esc Kill Switch (when no modal dialog is open) + F11 true borderless fullscreen
  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === 'F11') {
        e.preventDefault();
        toggleFullscreen();
      } else if (e.key === 'Escape' && !qrOpen && !noteOpen && !clipboardOpen) {
        triggerKillSwitch();
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [qrOpen, noteOpen, clipboardOpen, triggerKillSwitch, toggleFullscreen]);

  const isSpotlightMode =
    typeof window !== 'undefined' &&
    new URLSearchParams(window.location.search).get('mode') === 'spotlight';

  if (isSpotlightMode) {
    return <SpotlightBar onSubmitCommand={sendCommand} />;
  }

  return (
    <div className="h-screen w-screen overflow-hidden flex flex-col liquid-wallpaper">
      <header className="h-10 px-4 bg-dark-surface-container-lowest/75 backdrop-blur-xl border-b border-white/10 flex items-center justify-between shrink-0">
        <div className="flex items-center gap-2">
          <img src="/icon.png" alt="" className="w-5 h-5 object-contain" />
          <span className="font-headline text-sm font-semibold text-dark-on-surface">SideKick Companion</span>
          <span className="font-mono text-[11px] text-dark-on-surface-variant">v1.5.0 · Windows</span>
        </div>
        <div className="flex items-center gap-3">
          <span className="font-mono text-[11px] text-dark-on-surface-variant">
            {status?.phone_connected ? `LAN ${status.latency_ms ?? 14}ms` : 'Waiting for phone'}
          </span>
        </div>
      </header>

      <div className="flex-1 flex min-h-0 overflow-hidden">
        <SidebarNav
          activeTab={activeTab}
          killing={killing}
          notificationCount={notifications.length}
          onSelectTab={setActiveTab}
          onKillSwitch={triggerKillSwitch}
        />

        <main
          className={`flex-1 min-w-0 min-h-0 p-3.5 md:p-4 flex flex-col gap-3.5 w-full ${
            activeTab === 'home' ? 'overflow-hidden' : 'overflow-y-auto liquid-scroll'
          }`}
        >
          {activeTab === 'home' && (() => {
            const pendingApproval = timeline.find((e) => e.status === 'awaiting_confirmation' && e.source === 'pc');
            const activeTasks = notifications.filter(
              (n) => n.is_progress || (n.progress_max ?? 0) > 0 || n.indeterminate,
            );
            const firstTask = activeTasks[0];
            const firstPct =
              firstTask && (firstTask.progress_max ?? 0) > 0 && !firstTask.indeterminate
                ? Math.max(0, Math.min(100, Math.round(((firstTask.progress ?? 0) / (firstTask.progress_max ?? 1)) * 100)))
                : null;
            return (
              <>
                <HeroConnectionCard
                  status={status}
                  qr={qr}
                  onOpenQr={() => setQrOpen(true)}
                />

                {firstTask && (
                  <button
                    type="button"
                    onClick={() => setActiveTab('notifications')}
                    className="liquid-glass rounded-xl px-4 py-2 border border-dark-primary/35 flex items-center justify-between gap-3 shrink-0 hover:bg-white/5 text-left"
                  >
                    <div className="flex items-center gap-2 min-w-0">
                      <Activity className="w-4 h-4 text-dark-primary shrink-0" />
                      <span className="text-xs font-medium text-dark-on-surface truncate">
                        {firstTask.title || firstTask.app_name}
                        {activeTasks.length > 1 ? ` (+${activeTasks.length - 1} more)` : ''}
                      </span>
                    </div>
                    <span className="font-mono text-[11px] text-tier-phone-local shrink-0">
                      {firstPct !== null ? `${firstPct}%` : 'Running'} →
                    </span>
                  </button>
                )}

                {pendingApproval && (
                  <div className="liquid-glass-elevated rounded-xl px-4 py-3 border border-dark-primary/50 flex flex-wrap items-center justify-between gap-3 shrink-0">
                    <div className="flex items-start gap-2.5 min-w-0">
                      <ShieldAlert className="w-4 h-4 text-dark-primary shrink-0 mt-0.5" />
                      <div className="min-w-0">
                        <p className="text-xs font-semibold text-dark-on-surface">
                          Approve on PC before running on phone
                        </p>
                        <p className="text-[11px] text-dark-on-surface-variant truncate">
                          {pendingApproval.spoken_reply || pendingApproval.transcript}
                        </p>
                      </div>
                    </div>
                    <div className="flex items-center gap-2 shrink-0">
                      <button
                        type="button"
                        onClick={() => cancelCommand(pendingApproval.id)}
                        className="px-3 py-1 rounded-full bg-white/10 border border-white/15 text-dark-on-surface text-[11px] font-semibold hover:bg-red-500/20"
                      >
                        Cancel
                      </button>
                      <button
                        type="button"
                        onClick={() => approveCommand(pendingApproval.id)}
                        className="liquid-orb px-4 py-1 rounded-full text-dark-on-primary text-[11px] font-semibold"
                      >
                        Approve &amp; Run
                      </button>
                    </div>
                  </div>
                )}

                <VoiceCommandBar
                  hotkey={status?.hotkey ?? 'Ctrl+Alt+Space'}
                  dryRun={Boolean(status?.dry_run)}
                  sending={sendingCommand}
                  killSignal={killSignal}
                  voiceState={voiceState}
                  lastVoiceResult={lastVoiceResult}
                  onToggleDryRun={(val) => updateSettings({ dry_run: val })}
                  onSubmitCommand={sendCommand}
                  onNotify={showToast}
                />

                <div className="flex-1 min-h-0 grid grid-cols-1 lg:grid-cols-3 gap-3.5 items-stretch">
                  <section aria-label="Unified Activity Timeline" className="lg:col-span-2 flex flex-col min-h-0">
                    <ActivityTimeline
                      events={timeline}
                      compact
                      onRetry={(transcript) => sendCommand(transcript, status?.dry_run)}
                      onDelete={deleteTimelineEvent}
                      onClearAll={clearTimeline}
                      onApprove={approveCommand}
                      onCancel={cancelCommand}
                    />
                  </section>

                  <section aria-label="Shared Quick Utilities" className="flex flex-col min-h-0">
                    <QuickUtilities
                      onPushClipboard={() => setClipboardOpen(true)}
                      onOpenQuickNote={() => setNoteOpen(true)}
                    />
                  </section>
                </div>
              </>
            );
          })()}

          {activeTab === 'notifications' && (
            <NotificationsPanel
              notifications={notifications}
              phoneConnected={Boolean(status?.phone_connected)}
              phoneLocked={status?.phone_locked}
              onReply={replyNotification}
              onDismiss={dismissNotification}
            />
          )}

          {activeTab === 'activity' && (
            <ActivityPage
              events={timeline}
              onRetry={(transcript) => sendCommand(transcript, status?.dry_run)}
              onDelete={deleteTimelineEvent}
              onClearAll={clearTimeline}
              onApprove={approveCommand}
              onCancel={cancelCommand}
            />
          )}

          {activeTab === 'widgets' && (
            <WidgetsRulesPage
              pinned={pinned}
              automations={automations}
              onOpenNote={() => setNoteOpen(true)}
              onDeletePinned={deletePinned}
              onCreateAutomation={createAutomation}
              onToggleAutomation={toggleAutomation}
              onDeleteAutomation={deleteAutomation}
              onRunAutomation={runAutomation}
            />
          )}

          {activeTab === 'settings' && (
            <SettingsPage
              status={status}
              onOpenQr={() => setQrOpen(true)}
              onUpdateSettings={updateSettings}
              onSaveSecrets={saveSecrets}
              onRunDiagnostics={runDiagnosticsTest}
            />
          )}
        </main>
      </div>

      <QrPairingModal
        open={qrOpen}
        qr={qr}
        onClose={() => setQrOpen(false)}
        onRotate={rotateQrToken}
      />

      <QuickNoteModal
        open={noteOpen}
        onClose={() => setNoteOpen(false)}
        onSend={sendQuickNote}
      />

      <ClipboardPushModal
        open={clipboardOpen}
        items={clipboardItems}
        onClose={() => setClipboardOpen(false)}
        onRefresh={fetchClipboardHistory}
        onPushItem={(txt) => pushClipboard(txt)}
        onDeleteItem={deleteClipboardItem}
      />

      {toast && (
        <div
          role="status"
          aria-live="polite"
          className="fixed bottom-4 right-4 liquid-glass-elevated px-4 py-2 rounded-full text-xs font-semibold text-dark-on-surface border border-dark-primary/40 shadow-2xl z-50"
        >
          {toast}
        </div>
      )}
    </div>
  );
}

export default App;
