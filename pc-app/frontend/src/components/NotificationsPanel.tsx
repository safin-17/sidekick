import { useState } from 'react';
import { Bell, Send, X, MessageSquare, Activity, Check } from 'lucide-react';
import type { PhoneNotification } from '../types';

interface NotificationsPanelProps {
  notifications: PhoneNotification[];
  phoneConnected: boolean;
  phoneLocked?: boolean;
  onReply: (key: string, message: string, appName: string, sender: string) => Promise<boolean>;
  onDismiss: (key: string) => void;
}

function formatTime(ts: number): string {
  return new Date(ts).toLocaleTimeString([], { hour12: false, hour: '2-digit', minute: '2-digit' });
}

function isLiveProgressTask(n: PhoneNotification): boolean {
  return Boolean(n.is_progress || (n.progress_max ?? 0) > 0 || n.indeterminate);
}

function AppIcon({ src, name }: { src?: string; name: string }) {
  if (src) {
    return (
      <img
        src={src}
        alt={name}
        className="w-7 h-7 rounded-lg object-cover shrink-0 bg-black/40 border border-white/15"
      />
    );
  }
  const initial = (name || '?').trim().charAt(0).toUpperCase();
  return (
    <div className="w-7 h-7 rounded-lg bg-dark-primary/20 border border-dark-primary/40 text-dark-primary font-semibold text-xs flex items-center justify-center shrink-0">
      {initial}
    </div>
  );
}

export function NotificationsPanel({
  notifications,
  phoneConnected,
  phoneLocked,
  onReply,
  onDismiss,
}: NotificationsPanelProps) {
  const [drafts, setDrafts] = useState<Record<string, string>>({});
  const [sendingKey, setSendingKey] = useState<string | null>(null);
  const [sentKeys, setSentKeys] = useState<Record<string, boolean>>({});

  const liveTasks = notifications.filter(isLiveProgressTask);
  const alerts = notifications.filter((n) => !isLiveProgressTask(n));

  const handleSend = async (n: PhoneNotification, e: React.FormEvent) => {
    e.preventDefault();
    const text = (drafts[n.key] ?? '').trim();
    if (!text || sendingKey) return;
    setSendingKey(n.key);
    try {
      const ok = await onReply(n.key, text, n.app_name, n.title);
      if (ok) {
        setDrafts((prev) => ({ ...prev, [n.key]: '' }));
        setSentKeys((prev) => ({ ...prev, [n.key]: true }));
        window.setTimeout(() => {
          setSentKeys((prev) => {
            const next = { ...prev };
            delete next[n.key];
            return next;
          });
        }, 1600);
      }
    } finally {
      setSendingKey(null);
    }
  };

  return (
    <div className="flex flex-col gap-4 pb-6">
      <div className="liquid-glass rounded-xl p-5 flex flex-wrap items-center justify-between gap-3">
        <div>
          <h1 className="font-display text-2xl font-semibold">Live Phone Notifications &amp; Tasks</h1>
          <p className="text-sm text-dark-on-surface-variant">
            Real-time progress bars for backups, downloads, and updates — plus full message threads with inline reply.
          </p>
        </div>
        <div className="flex items-center gap-2 font-mono text-[11px]">
          {liveTasks.length > 0 && (
            <span className="px-2.5 py-1 rounded-full border bg-dark-primary/15 border-dark-primary/45 text-dark-primary">
              {liveTasks.length} running
            </span>
          )}
          <span
            className={`px-2.5 py-1 rounded-full border ${
              phoneConnected
                ? 'bg-status-lan/15 border-status-lan/45 text-status-lan'
                : 'bg-white/5 border-white/15 text-dark-on-surface-variant'
            }`}
          >
            {phoneConnected ? (phoneLocked ? 'Connected · Locked' : 'Connected') : 'Offline'}
          </span>
        </div>
      </div>

      {liveTasks.length > 0 && (
        <section className="flex flex-col gap-2.5">
          <div className="flex items-center gap-2 px-1">
            <Activity className="w-4 h-4 text-dark-primary" />
            <h2 className="text-xs font-semibold uppercase tracking-wider text-dark-primary">
              Live Tasks &amp; Progress
            </h2>
          </div>
          {liveTasks.map((n) => {
            const max = n.progress_max ?? 0;
            const cur = n.progress ?? 0;
            const hasDeterminate = max > 0 && !n.indeterminate;
            const pct = hasDeterminate ? Math.max(0, Math.min(100, Math.round((cur / max) * 100))) : null;
            return (
              <article
                key={n.key}
                className="liquid-glass-elevated rounded-xl p-4 border border-dark-primary/35 flex flex-col gap-2.5"
              >
                <div className="flex items-start justify-between gap-3">
                  <div className="flex items-start gap-2.5 min-w-0 flex-1">
                    <AppIcon src={n.app_icon} name={n.app_name || n.package_name} />
                    <div className="min-w-0 flex flex-col gap-0.5 flex-1">
                      <div className="flex items-center gap-2 flex-wrap">
                        <span className="px-2 py-0.5 rounded-full bg-dark-primary/20 border border-dark-primary/45 font-mono text-[10px] text-dark-primary">
                          {n.app_name || n.package_name}
                        </span>
                        <span className="text-sm font-semibold text-dark-on-surface truncate">
                          {n.title || 'Running task'}
                        </span>
                        <span className="font-mono text-[10px] text-tier-phone-local tabular-nums">
                          {pct !== null ? `${pct}%` : 'Running'}
                        </span>
                        <span className="font-mono text-[10px] text-dark-on-surface-variant tabular-nums">
                          {formatTime(n.ts)}
                        </span>
                      </div>
                      {(n.sub_text || n.text) && (
                        <p className="text-xs text-dark-on-surface-variant whitespace-pre-wrap break-words pt-0.5">
                          {n.text || n.sub_text}
                          {n.text && n.sub_text ? ` · ${n.sub_text}` : ''}
                        </p>
                      )}
                    </div>
                  </div>
                  <button
                    type="button"
                    aria-label="Dismiss task"
                    onClick={() => onDismiss(n.key)}
                    className="p-1.5 rounded-full text-dark-on-surface-variant hover:text-red-300 hover:bg-red-500/10 shrink-0"
                  >
                    <X className="w-4 h-4" />
                  </button>
                </div>

                <div className="w-full h-2 rounded-full bg-black/50 border border-white/10 overflow-hidden">
                  {pct !== null ? (
                    <div
                      className="h-full rounded-full bg-gradient-to-r from-sky-400 to-emerald-400 transition-all duration-300"
                      style={{ width: `${pct}%` }}
                    />
                  ) : (
                    <div className="h-full w-1/2 rounded-full bg-gradient-to-r from-sky-400/20 via-sky-300 to-emerald-400/40 animate-pulse" />
                  )}
                </div>
              </article>
            );
          })}
        </section>
      )}

      {alerts.length === 0 && liveTasks.length === 0 ? (
        <article className="liquid-glass rounded-xl p-8 text-center flex flex-col items-center gap-2">
          <Bell className="w-7 h-7 text-dark-primary/70" />
          <p className="text-sm font-semibold text-dark-on-surface">No active mirrored notifications</p>
          <p className="text-xs text-dark-on-surface-variant max-w-md">
            Enable <strong>Settings → Notification Mirror</strong> on your Android phone to stream backups, downloads,
            updates, Messenger, WhatsApp, Instagram, SMS, Gmail, and call alerts here.
          </p>
        </article>
      ) : (
        alerts.length > 0 && (
          <section className="flex flex-col gap-2.5">
            {liveTasks.length > 0 && (
              <h2 className="text-xs font-semibold uppercase tracking-wider text-dark-on-surface-variant px-1">
                Messages &amp; Alerts
              </h2>
            )}
            <div className="flex flex-col gap-3">
              {alerts.map((n) => {
                const draft = drafts[n.key] ?? '';
                const busy = sendingKey === n.key;
                const sent = Boolean(sentKeys[n.key]);
                const thread = Array.isArray(n.messages) && n.messages.length > 0 ? n.messages : null;
                return (
                  <article key={n.key} className="liquid-glass rounded-xl p-4 flex flex-col gap-2.5">
                    <div className="flex items-start justify-between gap-3">
                      <div className="flex items-start gap-2.5 min-w-0 flex-1">
                        <AppIcon src={n.app_icon} name={n.app_name || n.package_name} />
                        <div className="min-w-0 flex flex-col gap-1 flex-1">
                          <div className="flex items-center gap-2 flex-wrap">
                            <span className="px-2 py-0.5 rounded-full bg-dark-primary/15 border border-dark-primary/40 font-mono text-[10px] text-dark-primary">
                              {n.app_name || n.package_name}
                            </span>
                            <span className="text-sm font-semibold text-dark-on-surface truncate">
                              {n.title || 'Notification'}
                            </span>
                            {thread && thread.length > 1 && (
                              <span className="px-1.5 py-0.5 rounded-full bg-white/10 font-mono text-[9px] text-dark-on-surface-variant">
                                {thread.length} msgs
                              </span>
                            )}
                            <span className="font-mono text-[10px] text-dark-on-surface-variant tabular-nums">
                              {formatTime(n.ts)}
                            </span>
                          </div>

                          {thread ? (
                            <div className="flex flex-col gap-2 pt-1.5">
                              {thread.map((m, idx) => {
                                const isSelf = m.sender === 'You';
                                const senderLabel = (m.sender || '').trim();
                                const showSender =
                                  Boolean(senderLabel) &&
                                  senderLabel.toLowerCase() !== (n.title || '').trim().toLowerCase();
                                const showTime = thread.length > 1;
                                return (
                                  <div
                                    key={`${m.ts}-${idx}`}
                                    className={`rounded-[14px] px-4 py-2.5 text-[13px] leading-relaxed border max-w-[92%] ${
                                      isSelf
                                        ? 'self-end bg-dark-primary/20 border-dark-primary/40 text-dark-on-surface'
                                        : 'self-start bg-black/35 border-white/10 text-dark-on-surface-variant'
                                    }`}
                                  >
                                    {(showSender || showTime) && (
                                      <div className="flex items-center gap-3 justify-between text-[10px] font-mono opacity-75 mb-1">
                                        <span>{showSender ? senderLabel : ''}</span>
                                        {showTime && <span className="tabular-nums">{formatTime(m.ts)}</span>}
                                      </div>
                                    )}
                                    <p className="whitespace-pre-wrap break-words text-dark-on-surface">{m.text}</p>
                                  </div>
                                );
                              })}
                            </div>
                          ) : (
                            n.text && (
                              <p className="text-xs text-dark-on-surface-variant whitespace-pre-wrap break-words pt-0.5">
                                {n.text}
                              </p>
                            )
                          )}
                        </div>
                      </div>
                      <button
                        type="button"
                        aria-label="Dismiss notification"
                        onClick={() => onDismiss(n.key)}
                        className="p-1.5 rounded-full text-dark-on-surface-variant hover:text-red-300 hover:bg-red-500/10 shrink-0"
                      >
                        <X className="w-4 h-4" />
                      </button>
                    </div>

                    {n.can_reply && (
                      <form onSubmit={(e) => handleSend(n, e)} className="flex items-center gap-2 pt-1 pl-9">
                        <MessageSquare className="w-3.5 h-3.5 text-dark-primary shrink-0" />
                        <input
                          type="text"
                          value={draft}
                          onChange={(e) => setDrafts((prev) => ({ ...prev, [n.key]: e.target.value }))}
                          placeholder={`Reply to ${n.title || n.app_name}...`}
                          className="flex-1 rounded-full bg-black/40 border border-white/15 px-3.5 py-1.5 text-xs text-dark-on-surface placeholder:text-slate-500 focus:outline-none focus:border-dark-primary/60"
                        />
                        <button
                          type="submit"
                          disabled={busy || !draft.trim()}
                          className={`inline-flex items-center gap-1 px-3.5 py-1.5 rounded-full text-[11px] font-semibold disabled:opacity-55 shrink-0 ${
                            sent
                              ? 'bg-status-lan/25 border border-status-lan/55 text-status-lan btn-confirmed'
                              : 'liquid-orb text-dark-on-primary'
                          }`}
                        >
                          {sent ? <Check className="w-3 h-3" /> : <Send className="w-3 h-3" />}
                          {sent ? 'Sent ✓' : busy ? 'Sending...' : 'Reply'}
                        </button>
                      </form>
                    )}
                  </article>
                );
              })}
            </div>
          </section>
        )
      )}
    </div>
  );
}
