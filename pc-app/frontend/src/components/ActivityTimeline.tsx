import { useState } from 'react';
import { CheckCircle2, ShieldAlert, Clock, OctagonX, RotateCcw, ChevronDown, ChevronUp, Trash2, Pin } from 'lucide-react';
import { TIER_META, type TimelineEvent } from '../types';

interface ActivityTimelineProps {
  events: TimelineEvent[];
  onRetry?: (transcript: string) => void;
  onPinRule?: (transcript: string, planJson: Record<string, unknown>) => Promise<boolean> | void;
  onDelete?: (id: string) => void;
  onClearAll?: () => void;
  onApprove?: (id: string) => void;
  onCancel?: (id: string) => void;
  compact?: boolean;
}

function formatTime(ts: number): string {
  return new Date(ts).toLocaleTimeString([], { hour12: false, hour: '2-digit', minute: '2-digit', second: '2-digit' });
}

export function ActivityTimeline({
  events,
  onRetry,
  onPinRule,
  onDelete,
  onClearAll,
  onApprove,
  onCancel,
  compact = false,
}: ActivityTimelineProps) {
  const [expandedId, setExpandedId] = useState<string | null>(null);
  const [pinnedIds, setPinnedIds] = useState<Record<string, boolean>>({});
  const shown = compact ? events.slice(0, 12) : events;

  return (
    <article className="liquid-glass h-full min-h-0 rounded-xl p-4 flex flex-col gap-3">
      <header className="flex items-center justify-between gap-2 shrink-0">
        <h2 className="text-sm font-semibold text-dark-on-surface">Unified Activity Timeline</h2>
        <div className="flex items-center gap-2.5">
          {onClearAll && events.length > 0 && (
            <button
              type="button"
              onClick={onClearAll}
              className="px-2.5 py-0.5 rounded-full bg-white/5 border border-white/10 text-[11px] font-semibold text-dark-on-surface-variant hover:text-red-300 hover:border-red-400/40 transition-colors"
            >
              Clear All
            </button>
          )}
          <span className="font-mono text-[11px] text-status-lan">Live Sync</span>
        </div>
      </header>

      {shown.length === 0 ? (
        <div className="rounded-md bg-dark-surface-container-lowest/55 border border-white/10 p-5 text-center text-xs text-dark-on-surface-variant">
          No synced events yet. Send a command above, pick clipboard items to push, or scan the QR code from your Android phone.
        </div>
      ) : (
        <div className="flex-1 min-h-0 flex flex-col gap-2 overflow-y-auto liquid-scroll pr-1">
          {shown.map((evt) => {
            const tier = TIER_META[evt.ai_tier] ?? TIER_META.LOCAL_RULE;
            const expanded = expandedId === evt.id;

            const Icon =
              evt.status === 'completed'
                ? CheckCircle2
                : evt.status === 'awaiting_confirmation'
                  ? ShieldAlert
                  : evt.status === 'aborted'
                    ? OctagonX
                    : Clock;

            const iconColor =
              evt.status === 'completed'
                ? 'text-status-lan'
                : evt.status === 'awaiting_confirmation'
                  ? 'text-dark-primary'
                  : evt.status === 'aborted'
                    ? 'text-red-400'
                    : 'text-dark-on-surface-variant';

            return (
              <div
                key={evt.id}
                className="rounded-md bg-dark-surface-container-lowest/60 border border-white/10 p-2.5 flex flex-col gap-1.5 shrink-0"
              >
                <div className="flex items-start justify-between gap-2">
                  <div className="flex items-start gap-2 min-w-0">
                    <Icon className={`w-4 h-4 mt-0.5 shrink-0 ${iconColor}`} />
                    <div className="flex flex-col gap-0.5 min-w-0">
                      <span className="text-xs font-medium text-dark-on-surface break-words">{evt.transcript}</span>
                      {evt.spoken_reply && (
                        <span className="text-[11px] text-dark-on-surface-variant">{evt.spoken_reply}</span>
                      )}
                    </div>
                  </div>
                  <div className="flex items-center gap-1.5 shrink-0">
                    <span className={`px-2 py-0.5 rounded-full border font-mono text-[10px] ${tier.classes}`}>
                      {tier.badge}
                    </span>
                    <span className="font-mono text-[10px] text-dark-on-surface-variant tabular-nums">
                      {formatTime(evt.ts)}
                    </span>
                    {onDelete && (
                      <button
                        type="button"
                        aria-label="Remove from timeline"
                        onClick={() => onDelete(evt.id)}
                        className="p-1 rounded-full text-dark-on-surface-variant/70 hover:text-red-400 hover:bg-red-500/10 transition-colors"
                      >
                        <Trash2 className="w-3.5 h-3.5" />
                      </button>
                    )}
                  </div>
                </div>

                {evt.steps_status?.length > 0 && (
                  <div className="pl-6 flex flex-wrap gap-x-3 gap-y-0.5 text-[11px] text-dark-on-surface-variant">
                    {evt.steps_status.map((step, idx) => (
                      <span key={idx}>• {step.label}</span>
                    ))}
                  </div>
                )}

                {evt.status === 'awaiting_confirmation' && (onApprove || onCancel) && (
                  <div className="pl-6 pt-1 flex items-center gap-2">
                    {onApprove && (
                      <button
                        type="button"
                        onClick={() => onApprove(evt.id)}
                        className="liquid-orb px-3.5 py-1 rounded-full text-dark-on-primary text-[11px] font-semibold transition-transform active:scale-95"
                      >
                        Approve &amp; Run
                      </button>
                    )}
                    {onCancel && (
                      <button
                        type="button"
                        onClick={() => onCancel(evt.id)}
                        className="px-3 py-1 rounded-full bg-white/10 border border-white/15 text-dark-on-surface text-[11px] font-semibold hover:bg-red-500/20 hover:border-red-400/40"
                      >
                        Cancel
                      </button>
                    )}
                  </div>
                )}

                <div className="pl-6 flex items-center gap-3 text-[11px]">
                  {evt.dry_run && (
                    <span className="px-2 py-0.5 rounded-full bg-amber-400/15 border border-amber-400/40 text-amber-300 font-mono text-[10px]">
                      Dry-Run
                    </span>
                  )}
                  {evt.status === 'aborted' && (
                    <span className="px-2 py-0.5 rounded-full bg-red-500/15 border border-red-400/40 text-red-300 font-mono text-[10px]">
                      Aborted
                    </span>
                  )}
                  {evt.plan_json && (
                    <button
                      type="button"
                      onClick={() => setExpandedId(expanded ? null : evt.id)}
                      className="inline-flex items-center gap-1 text-dark-primary hover:underline"
                    >
                      {expanded ? <ChevronUp className="w-3.5 h-3.5" /> : <ChevronDown className="w-3.5 h-3.5" />}
                      JSON Plan
                    </button>
                  )}
                  {onPinRule &&
                    evt.plan_json &&
                    evt.status === 'completed' &&
                    evt.ai_tier !== 'LOCAL_RULE' &&
                    evt.ai_tier !== 'QUEUED' && (
                      <button
                        type="button"
                        onClick={async () => {
                          if (!evt.plan_json) return;
                          await onPinRule(evt.transcript, evt.plan_json);
                          setPinnedIds((prev) => ({ ...prev, [evt.id]: true }));
                        }}
                        className={`inline-flex items-center gap-1 transition-colors ${
                          pinnedIds[evt.id]
                            ? 'text-status-lan font-semibold'
                            : 'text-tier-phone-local hover:underline'
                        }`}
                      >
                        <Pin className="w-3 h-3" />
                        {pinnedIds[evt.id] ? 'Pinned ✓' : 'Pin as Local Rule'}
                      </button>
                    )}
                  {onRetry && (
                    <button
                      type="button"
                      onClick={() => onRetry(evt.transcript)}
                      className="inline-flex items-center gap-1 text-dark-on-surface-variant hover:text-dark-on-surface"
                    >
                      <RotateCcw className="w-3 h-3" />
                      Retry
                    </button>
                  )}
                </div>

                {expanded && evt.plan_json && (
                  <pre className="ml-6 p-2 rounded-sm bg-black/45 border border-white/10 font-mono text-[10px] text-slate-200 overflow-x-auto">
                    {JSON.stringify(evt.plan_json, null, 2)}
                  </pre>
                )}
              </div>
            );
          })}
        </div>
      )}
    </article>
  );
}
