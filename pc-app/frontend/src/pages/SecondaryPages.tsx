import { useEffect, useState } from 'react';
import { Trash2, Plus, Link2, StickyNote, CheckCircle2, XCircle, Sparkles, RefreshCw, Download, Play, Zap, Pin, Clock } from 'lucide-react';
import {
  TIER_META,
  type AutomationRule,
  type AutomationTarget,
  type AutomationTriggerType,
  type CustomRule,
  type DiagnosticCheck,
  type PinnedItem,
  type QueuedCommand,
  type RoutingMode,
  type SideKickStatus,
  type TimelineEvent,
} from '../types';
import { ActivityTimeline } from '../components/ActivityTimeline';

export function ActivityPage({
  events,
  queuedCommands = [],
  onRetry,
  onPinRule,
  onRetryQueued,
  onCancelQueued,
  onDelete,
  onClearAll,
  onApprove,
  onCancel,
}: {
  events: TimelineEvent[];
  queuedCommands?: QueuedCommand[];
  onRetry: (transcript: string) => void;
  onPinRule?: (transcript: string, planJson: Record<string, unknown>) => Promise<boolean> | void;
  onRetryQueued?: (id: string) => void;
  onCancelQueued?: (id: string) => void;
  onDelete: (id: string) => void;
  onClearAll: () => void;
  onApprove?: (id: string) => void;
  onCancel?: (id: string) => void;
}) {
  const [query, setQuery] = useState('');
  const filtered = events.filter(
    (e) =>
      e.transcript.toLowerCase().includes(query.toLowerCase()) ||
      e.spoken_reply.toLowerCase().includes(query.toLowerCase()) ||
      e.ai_tier.toLowerCase().includes(query.toLowerCase()),
  );
  const activeQueue = queuedCommands.filter((q) => q.status === 'queued' || q.status === 'expired');

  return (
    <div className="flex flex-col gap-5">
      <div className="liquid-glass rounded-xl p-5 flex flex-wrap items-center justify-between gap-3">
        <div>
          <h1 className="font-display text-2xl font-semibold">Activity & Audit Log</h1>
          <p className="text-sm text-dark-on-surface-variant">
            Every command, JSON action plan, clipboard push, and Kill Switch event synced with Android.
          </p>
        </div>
        <input
          type="search"
          value={query}
          onChange={(e) => setQuery(e.target.value)}
          placeholder="Filter events or tier..."
          className="rounded-full bg-black/40 border border-white/15 px-4 py-2 text-sm text-dark-on-surface focus:outline-none focus:border-dark-primary/60 w-64"
        />
      </div>

      {activeQueue.length > 0 && (
        <article className="liquid-glass rounded-xl p-4 border border-tier-queued/35 flex flex-col gap-2.5">
          <div className="flex items-center justify-between">
            <h2 className="text-sm font-semibold flex items-center gap-2 text-tier-queued">
              <Clock className="w-4 h-4" />
              Queue Manager ({activeQueue.length})
            </h2>
            <span className="font-mono text-[10px] text-dark-on-surface-variant">15-min TTL auto-expire</span>
          </div>
          {activeQueue.map((q) => {
            const minsLeft = Math.max(0, Math.ceil((q.expires_ts - Date.now()) / 60000));
            const expired = q.status === 'expired' || minsLeft === 0;
            return (
              <div
                key={q.id}
                className="rounded-md bg-black/35 border border-white/10 px-3 py-2 flex flex-wrap items-center justify-between gap-2"
              >
                <div className="min-w-0">
                  <p className="text-xs font-medium text-dark-on-surface truncate">{q.transcript}</p>
                  <p className="font-mono text-[10px] text-dark-on-surface-variant">
                    {expired ? 'Expired (TTL elapsed)' : `Expires in ~${minsLeft} min`} · {q.reason}
                  </p>
                </div>
                <div className="flex items-center gap-2 shrink-0">
                  {onRetryQueued && (
                    <button
                      type="button"
                      onClick={() => onRetryQueued(q.id)}
                      className="px-3 py-1 rounded-full bg-dark-primary/20 border border-dark-primary/45 text-dark-primary text-[11px] font-semibold"
                    >
                      Retry Now
                    </button>
                  )}
                  {onCancelQueued && (
                    <button
                      type="button"
                      onClick={() => onCancelQueued(q.id)}
                      className="px-3 py-1 rounded-full bg-white/10 border border-white/15 text-dark-on-surface-variant text-[11px] font-semibold hover:text-red-300"
                    >
                      Cancel
                    </button>
                  )}
                </div>
              </div>
            );
          })}
        </article>
      )}

      <ActivityTimeline
        events={filtered}
        onRetry={onRetry}
        onPinRule={onPinRule}
        onDelete={onDelete}
        onClearAll={onClearAll}
        onApprove={onApprove}
        onCancel={onCancel}
      />
    </div>
  );
}

const TRIGGER_LABELS: Record<AutomationTriggerType, string> = {
  schedule_daily: 'Daily at time',
  delay_minutes: 'After delay (min)',
  interval_minutes: 'Every N minutes',
  battery_below: 'Battery below %',
  battery_above: 'Battery above %',
  charging_started: 'When charging starts',
  notification_match: 'On notification match',
  phone_connected: 'When phone connects',
  phone_disconnected: 'When phone disconnects',
  manual: 'Manual / Voice only',
};

function describeTrigger(rule: AutomationRule): string {
  const cfg = rule.trigger_config || {};
  switch (rule.trigger_type) {
    case 'schedule_daily':
      return `Daily at ${String(cfg.time || '09:00')}`;
    case 'delay_minutes':
      return `Once in ${String(cfg.minutes || 1)} min`;
    case 'interval_minutes':
      return `Every ${String(cfg.minutes || 30)} min`;
    case 'battery_below':
      return `Battery ≤ ${String(cfg.percent ?? cfg.threshold ?? 20)}%`;
    case 'battery_above':
      return `Battery ≥ ${String(cfg.percent ?? cfg.threshold ?? 90)}%`;
    case 'notification_match': {
      const app = String(cfg.app || '');
      const contains = String(cfg.contains || cfg.keyword || '');
      return `Notif: ${[app, contains].filter(Boolean).join(' · ') || 'any'}`;
    }
    default:
      return TRIGGER_LABELS[rule.trigger_type] || rule.trigger_type;
  }
}

export function WidgetsRulesPage({
  pinned,
  automations,
  customRules = [],
  onOpenNote,
  onDeletePinned,
  onDeleteCustomRule,
  onCreateAutomation,
  onToggleAutomation,
  onDeleteAutomation,
  onRunAutomation,
}: {
  pinned: PinnedItem[];
  automations: AutomationRule[];
  customRules?: CustomRule[];
  onOpenNote: () => void;
  onDeletePinned: (id: string) => void;
  onDeleteCustomRule?: (id: string) => void;
  onCreateAutomation: (payload: {
    name: string;
    target: AutomationTarget;
    trigger_type: AutomationTriggerType;
    trigger_config: Record<string, unknown>;
    action_command: string;
  }) => Promise<boolean>;
  onToggleAutomation: (id: string, enabled: boolean) => void;
  onDeleteAutomation: (id: string) => void;
  onRunAutomation: (id: string) => void;
}) {
  const [showForm, setShowForm] = useState(false);
  const [name, setName] = useState('');
  const [target, setTarget] = useState<AutomationTarget>('pc');
  const [triggerType, setTriggerType] = useState<AutomationTriggerType>('phone_disconnected');
  const [triggerValue, setTriggerValue] = useState('');
  const [notifApp, setNotifApp] = useState('');
  const [actionCmd, setActionCmd] = useState('');

  const localRules = [
    { label: 'Open app', example: '"Open YouTube / Spotify"' },
    { label: 'Alarm & Timer', example: '"Set alarm for 7:00 AM" / "timer 5 min"' },
    { label: 'Automations', example: '"Lock my PC when phone disconnects"' },
    { label: 'SMS & WhatsApp', example: '"Text Rafi I am late"' },
    { label: 'Pin Reminder', example: '"Remind me to buy milk"' },
    { label: 'Clipboard Push', example: 'One-tap PC ↔ Phone sync' },
  ];

  const handleCreate = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!name.trim() || !actionCmd.trim()) return;
    const trigger_config: Record<string, unknown> = {};
    if (triggerType === 'schedule_daily') trigger_config.time = triggerValue.trim() || '23:00';
    if (triggerType === 'delay_minutes' || triggerType === 'interval_minutes') {
      trigger_config.minutes = Math.max(1, Number(triggerValue) || 15);
    }
    if (triggerType === 'battery_below' || triggerType === 'battery_above') {
      trigger_config.percent = Math.min(100, Math.max(1, Number(triggerValue) || (triggerType === 'battery_below' ? 20 : 90)));
    }
    if (triggerType === 'notification_match') {
      if (notifApp.trim()) trigger_config.app = notifApp.trim();
      if (triggerValue.trim()) trigger_config.contains = triggerValue.trim();
    }
    const ok = await onCreateAutomation({
      name: name.trim(),
      target,
      trigger_type: triggerType,
      trigger_config,
      action_command: actionCmd.trim(),
    });
    if (ok) {
      setName('');
      setActionCmd('');
      setTriggerValue('');
      setNotifApp('');
      setShowForm(false);
    }
  };

  return (
    <div className="flex flex-col gap-5">
      <div className="liquid-glass rounded-xl p-5 flex flex-wrap items-center justify-between gap-3">
        <div>
          <h1 className="font-display text-2xl font-semibold">Automations, Widgets &amp; Rules</h1>
          <p className="text-sm text-dark-on-surface-variant">
            Create cross-device automations on PC or Phone — via UI or voice (e.g. &ldquo;Create an automation on my PC to lock when my phone disconnects&rdquo;).
          </p>
        </div>
        <div className="flex items-center gap-2">
          <button
            type="button"
            onClick={() => setShowForm((v) => !v)}
            className="liquid-orb inline-flex items-center gap-1.5 px-4 py-2 rounded-full text-dark-on-primary text-xs font-semibold"
          >
            <Zap className="w-3.5 h-3.5" />
            {showForm ? 'Close Form' : 'New Automation'}
          </button>
          <button
            type="button"
            onClick={onOpenNote}
            className="inline-flex items-center gap-1.5 px-4 py-2 rounded-full bg-white/10 border border-white/15 text-dark-on-surface text-xs font-semibold hover:bg-white/15"
          >
            <Plus className="w-4 h-4" />
            Pinned Note
          </button>
        </div>
      </div>

      {showForm && (
        <form onSubmit={handleCreate} className="liquid-glass-elevated rounded-xl p-5 border border-dark-primary/40 flex flex-col gap-3">
          <h2 className="text-sm font-semibold text-dark-primary">Create Cross-Device Automation</h2>
          <div className="grid grid-cols-1 md:grid-cols-3 gap-3">
            <input
              required
              value={name}
              onChange={(e) => setName(e.target.value)}
              placeholder="Name (e.g. Lock when away)"
              className="rounded-lg bg-black/40 border border-white/15 px-3 py-2 text-xs text-dark-on-surface focus:outline-none focus:border-dark-primary/60"
            />
            <select
              value={target}
              onChange={(e) => setTarget(e.target.value as AutomationTarget)}
              className="rounded-lg bg-black/60 border border-white/15 px-3 py-2 text-xs text-dark-on-surface focus:outline-none focus:border-dark-primary/60"
            >
              <option value="pc">Run on PC</option>
              <option value="phone">Run on Phone</option>
              <option value="both">Run on Both</option>
            </select>
            <select
              value={triggerType}
              onChange={(e) => setTriggerType(e.target.value as AutomationTriggerType)}
              className="rounded-lg bg-black/60 border border-white/15 px-3 py-2 text-xs text-dark-on-surface focus:outline-none focus:border-dark-primary/60"
            >
              {Object.entries(TRIGGER_LABELS).map(([k, lbl]) => (
                <option key={k} value={k}>
                  {lbl}
                </option>
              ))}
            </select>
          </div>
          {(triggerType === 'schedule_daily' ||
            triggerType === 'delay_minutes' ||
            triggerType === 'interval_minutes' ||
            triggerType === 'battery_below' ||
            triggerType === 'battery_above' ||
            triggerType === 'notification_match') && (
            <div className="grid grid-cols-1 md:grid-cols-2 gap-3">
              {triggerType === 'notification_match' && (
                <input
                  value={notifApp}
                  onChange={(e) => setNotifApp(e.target.value)}
                  placeholder="App filter (optional, e.g. WhatsApp)"
                  className="rounded-lg bg-black/40 border border-white/15 px-3 py-2 text-xs text-dark-on-surface focus:outline-none focus:border-dark-primary/60"
                />
              )}
              <input
                value={triggerValue}
                onChange={(e) => setTriggerValue(e.target.value)}
                placeholder={
                  triggerType === 'schedule_daily'
                    ? 'Time (24h, e.g. 23:00)'
                    : triggerType === 'delay_minutes' || triggerType === 'interval_minutes'
                      ? 'Minutes (e.g. 30)'
                      : triggerType === 'battery_below' || triggerType === 'battery_above'
                        ? 'Battery % (e.g. 20)'
                        : 'Keyword (e.g. urgent)'
                }
                className="rounded-lg bg-black/40 border border-white/15 px-3 py-2 text-xs text-dark-on-surface focus:outline-none focus:border-dark-primary/60"
              />
            </div>
          )}
          <div className="flex flex-wrap gap-2">
            <input
              required
              value={actionCmd}
              onChange={(e) => setActionCmd(e.target.value)}
              placeholder='Action command (e.g. "lock my PC" or "turn on DND")'
              className="flex-1 min-w-[220px] rounded-lg bg-black/40 border border-white/15 px-3 py-2 text-xs text-dark-on-surface focus:outline-none focus:border-dark-primary/60"
            />
            <button
              type="submit"
              className="liquid-orb px-5 py-2 rounded-full text-dark-on-primary text-xs font-semibold"
            >
              Save &amp; Sync
            </button>
          </div>
        </form>
      )}

      <article className="liquid-glass rounded-xl p-5 flex flex-col gap-3">
        <div className="flex items-center justify-between">
          <h2 className="text-sm font-semibold flex items-center gap-2">
            <Zap className="w-4 h-4 text-dark-primary" />
            Synced Automations ({automations.length})
          </h2>
          <span className="font-mono text-[10px] text-dark-on-surface-variant">PC ↔ Phone live sync</span>
        </div>
        {automations.length === 0 ? (
          <p className="text-sm text-dark-on-surface-variant">
            No automations yet. Tap <strong>New Automation</strong> or say &ldquo;Create an automation on my PC to lock when my phone disconnects&rdquo;.
          </p>
        ) : (
          <div className="grid grid-cols-1 lg:grid-cols-2 gap-3">
            {automations.map((rule) => (
              <div
                key={rule.id}
                className="rounded-lg bg-black/35 border border-white/10 p-3.5 flex flex-col gap-2"
              >
                <div className="flex items-start justify-between gap-2">
                  <div className="min-w-0">
                    <div className="flex items-center gap-2 flex-wrap">
                      <span className="text-sm font-semibold text-dark-on-surface truncate">{rule.name}</span>
                      <span className="px-2 py-0.5 rounded-full bg-dark-primary/15 border border-dark-primary/35 font-mono text-[10px] text-dark-primary uppercase">
                        {rule.target}
                      </span>
                      <span className="font-mono text-[10px] text-tier-phone-local">
                        {describeTrigger(rule)}
                      </span>
                    </div>
                    <p className="text-xs text-dark-on-surface-variant mt-1 break-words">{rule.action_command}</p>
                  </div>
                  <div className="flex items-center gap-1 shrink-0">
                    <button
                      type="button"
                      title="Run now"
                      onClick={() => onRunAutomation(rule.id)}
                      className="p-1.5 rounded-full text-dark-primary hover:bg-dark-primary/15"
                    >
                      <Play className="w-3.5 h-3.5" />
                    </button>
                    <button
                      type="button"
                      title={rule.enabled ? 'Disable' : 'Enable'}
                      onClick={() => onToggleAutomation(rule.id, !rule.enabled)}
                      className={`px-2 py-0.5 rounded-full border font-mono text-[10px] ${
                        rule.enabled
                          ? 'bg-status-lan/15 border-status-lan/45 text-status-lan'
                          : 'bg-white/5 border-white/15 text-dark-on-surface-variant'
                      }`}
                    >
                      {rule.enabled ? 'ON' : 'OFF'}
                    </button>
                    <button
                      type="button"
                      aria-label={`Delete ${rule.name}`}
                      onClick={() => onDeleteAutomation(rule.id)}
                      className="p-1.5 rounded-full text-dark-on-surface-variant hover:text-red-400 hover:bg-red-500/10"
                    >
                      <Trash2 className="w-3.5 h-3.5" />
                    </button>
                  </div>
                </div>
                <div className="flex items-center justify-between text-[10px] font-mono text-dark-on-surface-variant">
                  <span>Created on {rule.created_by}</span>
                  <span>Runs: {rule.run_count}</span>
                </div>
              </div>
            ))}
          </div>
        )}
      </article>

      <div className="grid grid-cols-1 lg:grid-cols-2 gap-5">
        <article className="liquid-glass rounded-xl p-5 flex flex-col gap-3">
          <h2 className="text-sm font-semibold">Synced Pinned Items</h2>
          {pinned.length === 0 ? (
            <p className="text-sm text-dark-on-surface-variant">No pinned notes or links yet.</p>
          ) : (
            pinned.map((item) => (
              <div
                key={item.id}
                className="rounded-md bg-black/35 border border-white/10 p-3 flex items-start justify-between gap-3"
              >
                <div className="flex items-start gap-2.5 min-w-0">
                  {item.is_url ? (
                    <Link2 className="w-4 h-4 mt-0.5 text-dark-primary shrink-0" />
                  ) : (
                    <StickyNote className="w-4 h-4 mt-0.5 text-tier-phone-local shrink-0" />
                  )}
                  <div className="min-w-0">
                    <p className="text-sm font-semibold text-dark-on-surface truncate">{item.title}</p>
                    {item.body && (
                      <p className="text-xs text-dark-on-surface-variant break-all">{item.body}</p>
                    )}
                  </div>
                </div>
                <button
                  type="button"
                  aria-label={`Delete ${item.title}`}
                  onClick={() => onDeletePinned(item.id)}
                  className="p-1.5 rounded-full text-dark-on-surface-variant hover:text-red-400 hover:bg-red-500/10"
                >
                  <Trash2 className="w-4 h-4" />
                </button>
              </div>
            ))
          )}
        </article>

        <article className="liquid-glass rounded-xl p-5 flex flex-col gap-3">
          <div className="flex items-center justify-between">
            <h2 className="text-sm font-semibold">Tier 0 Local Rules</h2>
            <span className={`px-2 py-0.5 rounded-full border font-mono text-[11px] ${TIER_META.LOCAL_RULE.classes}`}>
              Local Rule
            </span>
          </div>
          {localRules.map((rule) => (
            <div key={rule.label} className="rounded-md bg-black/35 border border-white/10 p-3 flex justify-between gap-3">
              <span className="text-sm font-medium">{rule.label}</span>
              <span className="font-mono text-xs text-dark-on-surface-variant">{rule.example}</span>
            </div>
          ))}
        </article>
      </div>

      <article className="liquid-glass rounded-xl p-5 flex flex-col gap-3">
        <div className="flex items-center justify-between">
          <h2 className="text-sm font-semibold flex items-center gap-2">
            <Pin className="w-4 h-4 text-tier-phone-local" />
            Pinned Local Rules ({customRules.length})
          </h2>
          <span className="font-mono text-[10px] text-dark-on-surface-variant">Auto-promoted · &lt;5ms, zero tokens</span>
        </div>
        {customRules.length === 0 ? (
          <p className="text-xs text-dark-on-surface-variant">
            Click <strong>Pin as Local Rule</strong> on any completed LLM command in the Activity Timeline to make it execute instantly offline.
          </p>
        ) : (
          <div className="grid grid-cols-1 md:grid-cols-2 gap-2.5">
            {customRules.map((r) => (
              <div key={r.id} className="rounded-md bg-black/35 border border-white/10 px-3 py-2 flex items-center justify-between gap-2">
                <div className="min-w-0">
                  <p className="text-xs font-semibold text-dark-on-surface truncate">&ldquo;{r.phrase}&rdquo;</p>
                  <p className="font-mono text-[10px] text-dark-on-surface-variant">
                    Hits: {r.use_count} · From {r.created_by}
                  </p>
                </div>
                {onDeleteCustomRule && (
                  <button
                    type="button"
                    aria-label="Delete pinned rule"
                    onClick={() => onDeleteCustomRule(r.id)}
                    className="p-1.5 rounded-full text-dark-on-surface-variant hover:text-red-400 hover:bg-red-500/10"
                  >
                    <Trash2 className="w-3.5 h-3.5" />
                  </button>
                )}
              </div>
            ))}
          </div>
        )}
      </article>
    </div>
  );
}

const CLOUD2_PRESETS = [
  {
    id: 'groq',
    label: 'Groq',
    endpoint: 'https://api.groq.com/openai/v1',
    model: 'llama-3.1-8b-instant',
    keyUrl: 'https://console.groq.com/keys',
  },
  {
    id: 'openrouter',
    label: 'OpenRouter (Free)',
    endpoint: 'https://openrouter.ai/api/v1',
    model: 'meta-llama/llama-3.3-70b-instruct:free',
    keyUrl: 'https://openrouter.ai/keys',
  },
  {
    id: 'cerebras',
    label: 'Cerebras (Free)',
    endpoint: 'https://api.cerebras.ai/v1',
    model: 'llama3.1-8b',
    keyUrl: 'https://cloud.cerebras.ai',
  },
] as const;

const MODES: { id: RoutingMode; label: string }[] = [
  { id: 'AUTO', label: 'Auto (Full Chain)' },
  { id: 'LAPTOP_ONLY', label: 'Laptop Only' },
  { id: 'CLOUD_ONLY', label: 'Cloud Only' },
  { id: 'PHONE_LOCAL_ONLY', label: 'Phone Local AI Only' },
  { id: 'OFFLINE_RULES_ONLY', label: 'Offline Rules Only' },
];

export function SettingsPage({
  status,
  onOpenQr,
  onUpdateSettings,
  onSaveSecrets,
  onRunDiagnostics,
}: {
  status: SideKickStatus | null;
  onOpenQr: () => void;
  onUpdateSettings: (
    patch: Partial<{
      dry_run: boolean;
      routing_mode: RoutingMode;
      lan_endpoint: string;
      lan_model: string;
      cloud1_model: string;
      cloud2_endpoint: string;
      cloud2_model: string;
      notification_toasts_enabled: boolean;
      auto_otp_clipboard: boolean;
      mirror_pc_notifications: boolean;
      wake_word_enabled: boolean;
      confirm_before_sending_messages: boolean;
      notification_toast_apps: string[];
    }>,
  ) => void;
  onSaveSecrets: (payload: { gemini_api_key?: string; cloud2_api_key?: string }) => void;
  onRunDiagnostics: () => Promise<DiagnosticCheck[]>;
}) {
  const openExternal = (url: string) => {
    if (window.pywebview?.api?.open_external) {
      window.pywebview.api.open_external(url);
    } else {
      window.open(url, '_blank', 'noopener,noreferrer');
    }
  };
  const [ollamaStarting, setOllamaStarting] = useState(false);
  const [ollamaMsg, setOllamaMsg] = useState('');
  const [testAlertSent, setTestAlertSent] = useState(false);
  const [lanEndpoint, setLanEndpoint] = useState(status?.lan_endpoint || 'http://127.0.0.1:11434/v1');
  const [lanModel, setLanModel] = useState(status?.lan_model || 'llama3.2:3b');
  const [cloud1Model, setCloud1Model] = useState(status?.cloud1_model || 'gemini-3.5-flash-lite');
  const [cloud2Endpoint, setCloud2Endpoint] = useState(status?.cloud2_endpoint || 'https://api.groq.com/openai/v1');
  const [cloud2Model, setCloud2Model] = useState(status?.cloud2_model || 'llama-3.1-8b-instant');
  const [toastAppsText, setToastAppsText] = useState(
    (status?.notification_toast_apps ?? ['Messenger', 'WhatsApp', 'Instagram', 'Messages', 'Phone', 'Telegram', 'Gmail', 'Discord', 'Snapchat']).join(', '),
  );
  const [geminiKey, setGeminiKey] = useState('');
  const [cloud2Key, setCloud2Key] = useState('');
  const [checks, setChecks] = useState<DiagnosticCheck[]>([]);
  const [testing, setTesting] = useState(false);
  const [syncing, setSyncing] = useState(false);
  const [models, setModels] = useState<Array<{ id: string; name: string; size_label: string; ram_hint: string; cached_on_pc: boolean; downloading: boolean; progress: number; label: string }>>([]);

  useEffect(() => {
    if (status?.lan_endpoint) setLanEndpoint(status.lan_endpoint);
    if (status?.lan_model) setLanModel(status.lan_model);
    if (status?.cloud1_model) setCloud1Model(status.cloud1_model);
    if (status?.cloud2_endpoint) setCloud2Endpoint(status.cloud2_endpoint);
    if (status?.cloud2_model) setCloud2Model(status.cloud2_model);
    if (status?.notification_toast_apps) setToastAppsText(status.notification_toast_apps.join(', '));
  }, [status?.lan_endpoint, status?.lan_model, status?.cloud1_model, status?.cloud2_endpoint, status?.cloud2_model, status?.notification_toast_apps]);

  const loadModels = async () => {
    try {
      const r = await fetch('/api/models/catalog');
      if (r.ok) {
        const d = await r.json();
        setModels(d.items ?? []);
      }
    } catch {
      // ignore
    }
  };

  useEffect(() => {
    loadModels();
    const t = window.setInterval(loadModels, 2500);
    return () => window.clearInterval(t);
  }, []);

  const syncToPhone = async () => {
    setSyncing(true);
    try {
      await fetch('/api/sync/ai-config', { method: 'POST' });
    } finally {
      setSyncing(false);
    }
  };

  const cacheModelOnPc = async (id: string) => {
    await fetch(`/api/models/cache/${id}`, { method: 'POST' });
    loadModels();
  };

  const handleTest = async () => {
    setTesting(true);
    try {
      setChecks(await onRunDiagnostics());
    } finally {
      setTesting(false);
    }
  };

  const handleStartOllama = async () => {
    setOllamaStarting(true);
    setOllamaMsg('');
    try {
      const r = await fetch('/api/ollama/start', { method: 'POST' });
      const d = await r.json();
      setOllamaMsg(d.ok ? (d.started ? 'Started ✓' : 'Running ✓') : d.detail || 'Could not start');
      if (d.ok) setChecks(await onRunDiagnostics());
    } catch {
      setOllamaMsg('Failed');
    } finally {
      setOllamaStarting(false);
    }
  };

  const handleTestAlertPhone = async () => {
    try {
      const r = await fetch('/api/pc/notify-phone', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          title: 'SideKick PC Alert',
          body: 'PC-to-Phone notification mirror is live!',
          app_name: 'SideKick PC',
        }),
      });
      if (r.ok) {
        setTestAlertSent(true);
        window.setTimeout(() => setTestAlertSent(false), 1800);
      }
    } catch {
      // ignore
    }
  };

  return (
    <div className="flex flex-col gap-5 pb-8">
      <div className="liquid-glass rounded-xl p-5 flex items-center justify-between gap-4">
        <div>
          <h1 className="font-display text-2xl font-semibold">Settings & AI Router</h1>
          <p className="text-sm text-dark-on-surface-variant">
            Configure your free 6-tier fallback chain, store API keys securely, and run live diagnostics.
          </p>
        </div>
        <div className="flex items-center gap-2">
          <button
            type="button"
            onClick={handleTest}
            className="px-4 py-2 rounded-full bg-status-lan/20 border border-status-lan/45 text-status-lan text-xs font-semibold hover:bg-status-lan/30"
          >
            {testing ? 'Testing...' : 'Test All Connections'}
          </button>
          <button
            type="button"
            onClick={onOpenQr}
            className="liquid-orb px-5 py-2 rounded-full text-dark-on-primary text-xs font-semibold"
          >
            Show Pairing QR
          </button>
        </div>
      </div>

      {/* Live Diagnostics Results */}
      {checks.length > 0 && (
        <article className="liquid-glass rounded-xl p-4 grid grid-cols-1 md:grid-cols-2 lg:grid-cols-3 gap-2.5">
          {checks.map((c) => (
            <div
              key={c.id}
              className="rounded-md bg-black/35 border border-white/10 px-3 py-2.5 flex items-start gap-2"
            >
              {c.ok ? (
                <CheckCircle2 className="w-4 h-4 text-status-lan shrink-0 mt-0.5" />
              ) : (
                <XCircle className="w-4 h-4 text-red-400 shrink-0 mt-0.5" />
              )}
              <div className="min-w-0">
                <p className="text-xs font-semibold text-dark-on-surface">{c.name}</p>
                <p className="text-[11px] text-dark-on-surface-variant break-words">{c.detail}</p>
              </div>
            </div>
          ))}
        </article>
      )}

      {/* Quick Setup Guide */}
      <article className="liquid-glass rounded-xl p-5 flex flex-col gap-3">
        <div className="flex items-center gap-2">
          <Sparkles className="w-4 h-4 text-dark-primary" />
          <h2 className="text-sm font-semibold">Quick Setup Guide: Free AI &amp; Remote Access</h2>
        </div>
        <div className="grid grid-cols-1 md:grid-cols-2 gap-3 text-xs text-dark-on-surface-variant">
          <div className="rounded-md bg-black/35 border border-white/10 p-3 flex flex-col gap-1.5">
            <span className="font-semibold text-tier-laptop">1. Laptop LAN (Ollama, $0)</span>
            <span>
              Install from{' '}
              <button
                type="button"
                onClick={() => openExternal('https://ollama.com')}
                className="text-dark-primary underline decoration-dark-primary/40 hover:decoration-dark-primary cursor-pointer"
              >
                ollama.com ↗
              </button>{' '}
              → run <code className="text-dark-primary">ollama pull llama3.2:3b</code>. Runs on your RTX 4060 at port{' '}
              <code className="text-dark-primary">11434</code>.
            </span>
          </div>
          <div className="rounded-md bg-black/35 border border-white/10 p-3 flex flex-col gap-1.5">
            <span className="font-semibold text-tier-cloud-one">2. Cloud 1 (Gemini Free)</span>
            <span>
              Get a free API key at{' '}
              <button
                type="button"
                onClick={() => openExternal('https://aistudio.google.com/apikey')}
                className="text-dark-primary underline decoration-dark-primary/40 hover:decoration-dark-primary cursor-pointer"
              >
                aistudio.google.com/apikey ↗
              </button>
              , paste below, and click Save. Stored encrypted in Windows Credential Manager.
            </span>
          </div>
          <div className="rounded-md bg-black/35 border border-white/10 p-3 flex flex-col gap-1.5">
            <span className="font-semibold text-tier-cloud-two">3. Cloud 2 (Groq / Cerebras Free)</span>
            <span>
              Free key from{' '}
              <button
                type="button"
                onClick={() => openExternal('https://console.groq.com/keys')}
                className="text-dark-primary underline decoration-dark-primary/40 hover:decoration-dark-primary cursor-pointer"
              >
                console.groq.com/keys ↗
              </button>{' '}
              or{' '}
              <button
                type="button"
                onClick={() => openExternal('https://cloud.cerebras.ai')}
                className="text-dark-primary underline decoration-dark-primary/40 hover:decoration-dark-primary cursor-pointer"
              >
                cloud.cerebras.ai ↗
              </button>
              . Auto-switches on 429 or timeout.
            </span>
          </div>
          <div className="rounded-md bg-black/35 border border-white/10 p-3 flex flex-col gap-1.5">
            <div className="flex items-center justify-between gap-2 flex-wrap">
              <span className="font-semibold text-tier-phone-local">4. Away from Home (NetBird / Tailscale Free)</span>
              <span
                className={`px-2 py-0.5 rounded-full font-mono text-[10px] border ${
                  status?.remote_host
                    ? 'bg-status-lan/15 border-status-lan/45 text-status-lan'
                    : 'bg-white/5 border-white/15 text-dark-on-surface-variant'
                }`}
              >
                {status?.remote_host ? `VPN ${status.remote_host}` : 'VPN Not Connected'}
              </span>
            </div>
            <span>
              Install{' '}
              <button
                type="button"
                onClick={() => openExternal('https://netbird.io')}
                className="text-dark-primary underline decoration-dark-primary/40 hover:decoration-dark-primary cursor-pointer"
              >
                netbird.io ↗
              </button>{' '}
              or{' '}
              <button
                type="button"
                onClick={() => openExternal('https://tailscale.com/download')}
                className="text-dark-primary underline decoration-dark-primary/40 hover:decoration-dark-primary cursor-pointer"
              >
                tailscale.com/download ↗
              </button>{' '}
              on PC &amp; phone, sign into the same account, and connect. SideKick auto-switches away from Wi-Fi!
            </span>
          </div>
        </div>
      </article>

      <div className="grid grid-cols-1 lg:grid-cols-2 gap-5">
        <article className="liquid-glass rounded-xl p-5 flex flex-col gap-4">
          <h2 className="text-sm font-semibold">Routing Controls</h2>
          <div className="flex flex-wrap gap-2">
            {MODES.map((m) => {
              const active = (status?.routing_mode ?? 'AUTO') === m.id;
              return (
                <button
                  key={m.id}
                  type="button"
                  onClick={() => onUpdateSettings({ routing_mode: m.id })}
                  className={`px-3 py-1.5 rounded-full border text-xs font-semibold transition-colors ${
                    active
                      ? 'bg-dark-primary/25 border-dark-primary/60 text-dark-primary'
                      : 'bg-black/30 border-white/15 text-dark-on-surface-variant hover:text-dark-on-surface'
                  }`}
                >
                  {m.label}
                </button>
              );
            })}
          </div>

          <label className="flex items-center justify-between rounded-md bg-black/35 border border-white/10 p-3 cursor-pointer">
            <div>
              <p className="text-sm font-medium">Dry-Run Mode</p>
              <p className="text-xs text-dark-on-surface-variant">Preview planned actions without executing on phone</p>
            </div>
            <input
              type="checkbox"
              checked={Boolean(status?.dry_run)}
              onChange={(e) => onUpdateSettings({ dry_run: e.target.checked })}
              className="w-4 h-4"
            />
          </label>

          <div className="flex flex-col gap-2 pt-1">
            <p className="text-xs font-semibold text-tier-laptop">Tier 1 — Ollama / LM Studio Endpoint</p>
            <input
              type="text"
              value={lanEndpoint}
              onChange={(e) => setLanEndpoint(e.target.value)}
              placeholder="http://127.0.0.1:11434/v1"
              className="rounded-md bg-black/40 border border-white/15 px-3 py-2 text-xs text-dark-on-surface font-mono"
            />
            <div className="flex gap-2">
              <input
                type="text"
                value={lanModel}
                onChange={(e) => setLanModel(e.target.value)}
                placeholder="llama3.2:3b"
                className="flex-1 rounded-md bg-black/40 border border-white/15 px-3 py-2 text-xs text-dark-on-surface font-mono"
              />
              <button
                type="button"
                disabled={ollamaStarting}
                onClick={handleStartOllama}
                className="px-3.5 py-2 rounded-full bg-status-lan/20 border border-status-lan/45 text-status-lan text-xs font-semibold shrink-0 disabled:opacity-60"
              >
                {ollamaStarting ? 'Starting...' : ollamaMsg || 'Start Ollama'}
              </button>
              <button
                type="button"
                onClick={() => onUpdateSettings({ lan_endpoint: lanEndpoint, lan_model: lanModel })}
                className="px-4 py-2 rounded-full bg-dark-primary/20 border border-dark-primary/50 text-dark-primary text-xs font-semibold shrink-0"
              >
                Save
              </button>
            </div>
          </div>

          <label className="flex items-center justify-between rounded-md bg-black/35 border border-white/10 p-3 cursor-pointer">
            <div>
              <p className="text-sm font-medium">Hands-Free Wake Word (&ldquo;Hey SideKick&rdquo;)</p>
              <p className="text-xs text-dark-on-surface-variant">Optional · zero Whisper CPU during silence, opens Spotlight on trigger</p>
            </div>
            <input
              type="checkbox"
              checked={Boolean(status?.wake_word_enabled)}
              onChange={(e) => onUpdateSettings({ wake_word_enabled: e.target.checked })}
              className="w-4 h-4"
            />
          </label>
          <label className="flex items-center justify-between rounded-md bg-black/35 border border-white/10 p-3 cursor-pointer">
            <div>
              <p className="text-sm font-medium">Confirm Before Sending Messages</p>
              <p className="text-xs text-dark-on-surface-variant">Optional Red Safety Gate before SMS/WhatsApp/Messenger actions</p>
            </div>
            <input
              type="checkbox"
              checked={Boolean(status?.confirm_before_sending_messages)}
              onChange={(e) => onUpdateSettings({ confirm_before_sending_messages: e.target.checked })}
              className="w-4 h-4"
            />
          </label>
        </article>

        <article className="liquid-glass rounded-xl p-5 flex flex-col gap-4">
          <h2 className="text-sm font-semibold">Free Cloud API Keys (Encrypted)</h2>

          <div className="flex flex-col gap-2">
            <div className="flex items-center justify-between">
              <span className="text-xs font-semibold text-tier-cloud-one">Tier 2 — Gemini Flash-Lite</span>
              <span className="font-mono text-[11px] text-dark-on-surface-variant">
                {status?.secrets?.gemini_api_key_set ? '✓ Saved (auto-syncs to phone)' : 'Not set'}
              </span>
            </div>
            <input
              type="text"
              value={cloud1Model}
              onChange={(e) => setCloud1Model(e.target.value)}
              className="rounded-md bg-black/40 border border-white/15 px-3 py-2 text-xs font-mono text-dark-on-surface"
            />
            <div className="flex gap-2">
              <input
                type="password"
                value={geminiKey}
                onChange={(e) => setGeminiKey(e.target.value)}
                placeholder="Paste Gemini API key (AIza...)"
                className="flex-1 rounded-md bg-black/40 border border-white/15 px-3 py-2 text-xs text-dark-on-surface"
              />
              <button
                type="button"
                onClick={() => {
                  onUpdateSettings({ cloud1_model: cloud1Model });
                  if (geminiKey.trim()) {
                    onSaveSecrets({ gemini_api_key: geminiKey });
                    setGeminiKey('');
                  }
                }}
                className="px-4 py-2 rounded-full bg-tier-cloud-one/20 border border-tier-cloud-one/50 text-tier-cloud-one text-xs font-semibold"
              >
                Save
              </button>
            </div>
          </div>

          <div className="flex flex-col gap-2 pt-2 border-t border-white/10">
            {(() => {
              const activePreset =
                CLOUD2_PRESETS.find((p) => cloud2Endpoint.includes(new URL(p.endpoint).host)) ?? CLOUD2_PRESETS[0];
              return (
                <>
                  <div className="flex items-center justify-between gap-2">
                    <span className="text-xs font-semibold text-tier-cloud-two">Tier 3 — Free Cloud Backup</span>
                    <div className="flex items-center gap-2">
                      <button
                        type="button"
                        onClick={() => {
                          const url = activePreset.keyUrl;
                          if (window.pywebview?.api?.open_external) {
                            window.pywebview.api.open_external(url);
                          } else {
                            window.open(url, '_blank', 'noopener,noreferrer');
                          }
                        }}
                        className="text-[11px] font-semibold text-dark-primary hover:underline"
                      >
                        Get Free {activePreset.label.split(' ')[0]} Key ↗
                      </button>
                      <span className="font-mono text-[11px] text-dark-on-surface-variant">
                        {status?.secrets?.cloud2_api_key_set ? '✓ Saved (auto-syncs to phone)' : 'Not set'}
                      </span>
                    </div>
                  </div>
                  <div className="flex flex-wrap gap-1.5">
                    {CLOUD2_PRESETS.map((preset) => {
                      const selected = cloud2Endpoint.trim() === preset.endpoint;
                      return (
                        <button
                          key={preset.id}
                          type="button"
                          onClick={() => {
                            setCloud2Endpoint(preset.endpoint);
                            setCloud2Model(preset.model);
                          }}
                          className={`px-2.5 py-1 rounded-full border text-[11px] font-semibold transition-colors ${
                            selected
                              ? 'bg-tier-cloud-two/25 border-tier-cloud-two/60 text-tier-cloud-two'
                              : 'bg-black/30 border-white/15 text-dark-on-surface-variant hover:text-dark-on-surface'
                          }`}
                        >
                          {preset.label}
                        </button>
                      );
                    })}
                  </div>
                </>
              );
            })()}
            <input
              type="text"
              value={cloud2Endpoint}
              onChange={(e) => setCloud2Endpoint(e.target.value)}
              className="rounded-md bg-black/40 border border-white/15 px-3 py-2 text-xs font-mono text-dark-on-surface"
            />
            <input
              type="text"
              value={cloud2Model}
              onChange={(e) => setCloud2Model(e.target.value)}
              className="rounded-md bg-black/40 border border-white/15 px-3 py-2 text-xs font-mono text-dark-on-surface"
            />
            <div className="flex gap-2">
              <input
                type="password"
                value={cloud2Key}
                onChange={(e) => setCloud2Key(e.target.value)}
                placeholder="Paste Groq / OpenRouter API key"
                className="flex-1 rounded-md bg-black/40 border border-white/15 px-3 py-2 text-xs text-dark-on-surface"
              />
              <button
                type="button"
                onClick={() => {
                  onUpdateSettings({ cloud2_endpoint: cloud2Endpoint, cloud2_model: cloud2Model });
                  if (cloud2Key.trim()) {
                    onSaveSecrets({ cloud2_api_key: cloud2Key });
                    setCloud2Key('');
                  }
                }}
                className="px-4 py-2 rounded-full bg-tier-cloud-two/20 border border-tier-cloud-two/50 text-tier-cloud-two text-xs font-semibold"
              >
                Save
              </button>
            </div>
          </div>

          <button
            type="button"
            onClick={syncToPhone}
            className="mt-1 inline-flex items-center justify-center gap-2 px-4 py-2 rounded-full bg-dark-primary/20 border border-dark-primary/50 text-dark-primary text-xs font-semibold hover:bg-dark-primary/30"
          >
            <RefreshCw className={`w-3.5 h-3.5 ${syncing ? 'animate-spin' : ''}`} />
            {syncing ? 'Syncing to Phone...' : 'Sync AI Keys & Models to Phone'}
          </button>
        </article>
      </div>

      {/* Live Notification Mirror & Windows Toasts */}
      <article className="liquid-glass rounded-xl p-5 flex flex-col gap-3">
        <div>
          <h2 className="text-sm font-semibold">Live Notification Mirror &amp; Windows Toasts</h2>
          <p className="text-xs text-dark-on-surface-variant">
            All active phone alerts appear in the Notifications tab. Windows toast popups trigger only for the apps listed below.
          </p>
        </div>
        <label className="flex items-center justify-between rounded-md bg-black/35 border border-white/10 p-3 cursor-pointer">
          <div>
            <p className="text-sm font-medium">Windows Desktop Toasts</p>
            <p className="text-xs text-dark-on-surface-variant">Show popup alert on PC for incoming messages/calls</p>
          </div>
          <input
            type="checkbox"
            checked={status?.notification_toasts_enabled ?? true}
            onChange={(e) => onUpdateSettings({ notification_toasts_enabled: e.target.checked })}
            className="w-4 h-4"
          />
        </label>
        <label className="flex items-center justify-between rounded-md bg-black/35 border border-white/10 p-3 cursor-pointer">
          <div>
            <p className="text-sm font-medium">Auto OTP / 2FA → Windows Clipboard</p>
            <p className="text-xs text-dark-on-surface-variant">Automatically copy incoming login codes so you can press Ctrl+V right away</p>
          </div>
          <input
            type="checkbox"
            checked={status?.auto_otp_clipboard ?? true}
            onChange={(e) => onUpdateSettings({ auto_otp_clipboard: e.target.checked })}
            className="w-4 h-4"
          />
        </label>
        <div className="flex items-center justify-between gap-3 rounded-md bg-black/35 border border-white/10 p-3">
          <div>
            <p className="text-sm font-medium">Mirror PC Alerts → Phone</p>
            <p className="text-xs text-dark-on-surface-variant">Forward Windows toasts &amp; automation alerts to your Android notification shade</p>
          </div>
          <div className="flex items-center gap-3 shrink-0">
            <button
              type="button"
              onClick={handleTestAlertPhone}
              className="px-3 py-1 rounded-full bg-dark-primary/15 border border-dark-primary/40 text-dark-primary text-[11px] font-semibold"
            >
              {testAlertSent ? 'Sent ✓' : 'Test Alert'}
            </button>
            <input
              type="checkbox"
              checked={status?.mirror_pc_notifications ?? true}
              onChange={(e) => onUpdateSettings({ mirror_pc_notifications: e.target.checked })}
              className="w-4 h-4"
            />
          </div>
        </div>
        <div className="flex gap-2">
          <input
            type="text"
            value={toastAppsText}
            onChange={(e) => setToastAppsText(e.target.value)}
            placeholder="Messenger, WhatsApp, Instagram, Messages, Gmail"
            className="flex-1 rounded-md bg-black/40 border border-white/15 px-3 py-2 text-xs text-dark-on-surface font-mono"
          />
          <button
            type="button"
            onClick={() =>
              onUpdateSettings({
                notification_toast_apps: toastAppsText
                  .split(',')
                  .map((s) => s.trim())
                  .filter(Boolean),
              })
            }
            className="px-4 py-2 rounded-full bg-dark-primary/20 border border-dark-primary/50 text-dark-primary text-xs font-semibold shrink-0"
          >
            Save
          </button>
        </div>
      </article>

      {/* Fast LAN Phone Model Cache */}
      <article className="liquid-glass rounded-xl p-5 flex flex-col gap-3">
        <div>
          <h2 className="text-sm font-semibold">Fast LAN Phone Model Cache</h2>
          <p className="text-xs text-dark-on-surface-variant">
            Download a local model once on your PC&apos;s fast connection so your phone pulls it over Wi-Fi in seconds instead of slowly from Hugging Face.
          </p>
        </div>
        <div className="grid grid-cols-1 md:grid-cols-2 gap-3">
          {models.map((m) => (
            <div key={m.id} className="rounded-md bg-black/35 border border-white/10 p-3 flex items-center justify-between gap-3">
              <div className="min-w-0">
                <p className="text-xs font-semibold text-dark-on-surface truncate">{m.name}</p>
                <p className="text-[11px] font-mono text-dark-on-surface-variant">
                  {m.size_label} · {m.ram_hint}
                  {m.cached_on_pc ? ' · Cached on PC' : m.downloading ? ` · ${m.label || `${Math.round(m.progress * 100)}%`}` : ''}
                </p>
              </div>
              <button
                type="button"
                disabled={m.cached_on_pc || m.downloading}
                onClick={() => cacheModelOnPc(m.id)}
                className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-full bg-tier-phone-local/20 border border-tier-phone-local/45 text-tier-phone-local text-[11px] font-semibold shrink-0 disabled:opacity-60"
              >
                <Download className="w-3.5 h-3.5" />
                {m.cached_on_pc ? 'Ready' : m.downloading ? `${Math.round(m.progress * 100)}%` : 'Cache on PC'}
              </button>
            </div>
          ))}
        </div>
      </article>
    </div>
  );
}
