import { useEffect, useRef, useState } from 'react';
import { Check, Image as ImageIcon, RefreshCw, Send, Trash2, X } from 'lucide-react';
import type { ClipboardItem } from '../types';

interface ClipboardPushModalProps {
  open: boolean;
  items: ClipboardItem[];
  onClose: () => void;
  onRefresh: (refreshWin: boolean) => Promise<ClipboardItem[]>;
  onPushItem: (text: string) => Promise<boolean>;
  onPushImage: (itemId?: string) => Promise<boolean>;
  onDeleteItem: (id: string) => Promise<void>;
}

function formatRelative(ts: number): string {
  const diffSec = Math.max(0, Math.floor((Date.now() - ts) / 1000));
  if (diffSec < 60) return `${diffSec}s ago`;
  const diffMin = Math.floor(diffSec / 60);
  if (diffMin < 60) return `${diffMin}m ago`;
  const diffHr = Math.floor(diffMin / 60);
  if (diffHr < 24) return `${diffHr}h ago`;
  return new Date(ts).toLocaleDateString();
}

export function ClipboardPushModal({
  open,
  items,
  onClose,
  onRefresh,
  onPushItem,
  onPushImage,
  onDeleteItem,
}: ClipboardPushModalProps) {
  const ref = useRef<HTMLDialogElement>(null);
  const [filter, setFilter] = useState('');
  const [customText, setCustomText] = useState('');
  const [refreshing, setRefreshing] = useState(false);
  const [sentIds, setSentIds] = useState<Record<string, boolean>>({});
  const [expandedIds, setExpandedIds] = useState<Record<string, boolean>>({});

  useEffect(() => {
    const dialog = ref.current;
    if (!dialog) return;
    if (open && !dialog.open) {
      dialog.showModal();
      setRefreshing(true);
      onRefresh(true).finally(() => setRefreshing(false));
    } else if (!open && dialog.open) {
      dialog.close();
    }
  }, [open, onRefresh]);

  // Fallback light-dismiss for runtimes without <dialog closedby="any"> (Modern Web Guidance)
  useEffect(() => {
    const dialog = ref.current;
    if (!dialog || 'closedBy' in HTMLDialogElement.prototype) return;
    let pressedOutside = false;
    const isOutside = (e: PointerEvent) => {
      const r = dialog.getBoundingClientRect();
      return e.clientX < r.left || e.clientX > r.right || e.clientY < r.top || e.clientY > r.bottom;
    };
    const onDown = (e: PointerEvent) => {
      pressedOutside = isOutside(e);
    };
    const onUp = (e: PointerEvent) => {
      if (pressedOutside && isOutside(e)) dialog.close();
    };
    dialog.addEventListener('pointerdown', onDown);
    dialog.addEventListener('pointerup', onUp);
    return () => {
      dialog.removeEventListener('pointerdown', onDown);
      dialog.removeEventListener('pointerup', onUp);
    };
  }, []);

  const handlePush = async (id: string, text: string) => {
    const ok = await onPushItem(text);
    if (ok) {
      setSentIds((prev) => ({ ...prev, [id]: true }));
      window.setTimeout(() => {
        setSentIds((prev) => {
          const next = { ...prev };
          delete next[id];
          return next;
        });
      }, 1800);
    }
  };

  const handleCustomSend = async (e: React.FormEvent) => {
    e.preventDefault();
    const trimmed = customText.trim();
    if (!trimmed) return;
    const ok = await onPushItem(trimmed);
    if (ok) {
      setCustomText('');
      onRefresh(false);
    }
  };

  const filtered = items.filter((item) =>
    item.text.toLowerCase().includes(filter.trim().toLowerCase()),
  );

  return (
    <dialog
      ref={ref}
      aria-labelledby="clipboard-dialog-title"
      onClose={onClose}
      {...({ closedby: 'any' } as Record<string, string>)}
      className="bg-transparent p-0 max-w-2xl w-[92vw] rounded-xl"
    >
      <div className="liquid-glass-elevated rounded-xl p-5 text-dark-on-surface flex flex-col gap-3.5 max-h-[82vh]">
        <div className="flex items-center justify-between gap-2 shrink-0">
          <div>
            <h1 id="clipboard-dialog-title" className="font-display text-lg font-semibold">
              Push Clipboard Message
            </h1>
            <p className="text-xs text-dark-on-surface-variant">
              Choose individual messages from your Windows clipboard history to send to your phone.
            </p>
          </div>
          <div className="flex items-center gap-2 shrink-0">
            <button
              type="button"
              onClick={() => {
                setRefreshing(true);
                onRefresh(true).finally(() => setRefreshing(false));
              }}
              className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-full bg-white/10 hover:bg-white/15 border border-white/10 text-xs font-semibold transition-colors"
            >
              <RefreshCw className={`w-3.5 h-3.5 ${refreshing ? 'animate-spin' : ''}`} />
              Refresh
            </button>
            <form method="dialog">
              <button
                type="submit"
                aria-label="Close clipboard picker"
                className="p-2 rounded-full bg-white/10 hover:bg-white/20 transition-colors"
              >
                <X className="w-4 h-4" />
              </button>
            </form>
          </div>
        </div>

        <div className="flex flex-col sm:flex-row gap-2 shrink-0">
          <input
            type="search"
            autoFocus
            value={filter}
            onChange={(e) => setFilter(e.target.value)}
            placeholder="Filter clipboard messages & images..."
            className="flex-1 rounded-full bg-black/45 border border-white/15 px-3.5 py-2 text-xs text-dark-on-surface placeholder:text-slate-500 focus:outline-none focus:border-dark-primary/60"
          />
          <button
            type="button"
            onClick={async () => {
              await onPushImage();
              onRefresh(false);
            }}
            className="inline-flex items-center justify-center gap-1.5 px-3.5 py-2 rounded-full bg-dark-primary/20 border border-dark-primary/50 text-dark-primary text-xs font-semibold hover:bg-dark-primary/30 shrink-0"
          >
            <ImageIcon className="w-3.5 h-3.5" />
            Push Screenshot / Image
          </button>
        </div>

        <form onSubmit={handleCustomSend} className="flex items-center gap-2 shrink-0">
          <input
            type="text"
            value={customText}
            onChange={(e) => setCustomText(e.target.value)}
            placeholder="Or type a custom message to push individually..."
            className="flex-1 rounded-full bg-black/35 border border-white/10 px-3.5 py-1.5 text-xs text-dark-on-surface placeholder:text-slate-500 focus:outline-none focus:border-dark-primary/60"
          />
          <button
            type="submit"
            disabled={!customText.trim()}
            className="liquid-orb inline-flex items-center gap-1.5 px-3.5 py-1.5 rounded-full text-dark-on-primary text-xs font-semibold shrink-0 disabled:opacity-50"
          >
            <Send className="w-3 h-3" />
            Push
          </button>
        </form>

        <div className="flex-1 min-h-0 overflow-y-auto liquid-scroll flex flex-col gap-2 pr-1">
          {filtered.length === 0 ? (
            <div className="rounded-md bg-black/35 border border-white/10 p-6 text-center text-xs text-dark-on-surface-variant">
              {refreshing
                ? 'Loading Windows clipboard history...'
                : 'No clipboard messages yet. Copy any text on Windows and click Refresh.'}
            </div>
          ) : (
            filtered.map((item) => {
              const isSent = Boolean(sentIds[item.id]);
              const isLong = item.text.length > 180;
              const isExpanded = Boolean(expandedIds[item.id]);
              const shownText = isLong && !isExpanded ? `${item.text.slice(0, 180)}…` : item.text;

              return (
                <div
                  key={item.id}
                  className="rounded-md bg-black/40 border border-white/10 p-3 flex items-start justify-between gap-3 hover:border-white/20 transition-colors"
                >
                  <div className="min-w-0 flex-1 flex flex-col gap-1.5">
                    {item.item_type === 'image' && item.image_url ? (
                      <div className="flex flex-col gap-1.5">
                        <img
                          src={item.image_url}
                          alt={item.text}
                          className="max-h-36 rounded-lg border border-white/10 object-contain bg-black/50 self-start"
                        />
                        <p className="text-[11px] text-dark-on-surface-variant">{item.text}</p>
                      </div>
                    ) : (
                      <p className="text-xs text-dark-on-surface whitespace-pre-wrap break-words leading-relaxed">
                        {shownText}
                      </p>
                    )}
                    <div className="flex flex-wrap items-center gap-2 text-[10px] font-mono text-dark-on-surface-variant">
                      <span className="px-1.5 py-0.5 rounded-full bg-white/5 border border-white/10 uppercase">
                        {item.source === 'phone' ? 'Phone' : 'Windows'}
                      </span>
                      <span>{item.item_type === 'image' ? 'Image' : `${item.text.length} chars`}</span>
                      <span>{formatRelative(item.ts)}</span>
                      {item.item_type !== 'image' && isLong && (
                        <button
                          type="button"
                          onClick={() =>
                            setExpandedIds((prev) => ({ ...prev, [item.id]: !isExpanded }))
                          }
                          className="text-dark-primary hover:underline"
                        >
                          {isExpanded ? 'Show less' : 'Show full'}
                        </button>
                      )}
                    </div>
                  </div>

                  <div className="flex items-center gap-1.5 shrink-0">
                    <button
                      type="button"
                      onClick={() =>
                        item.item_type === 'image'
                          ? onPushImage(item.id).then((ok) => {
                              if (ok) {
                                setSentIds((prev) => ({ ...prev, [item.id]: true }));
                                window.setTimeout(() => {
                                  setSentIds((prev) => {
                                    const next = { ...prev };
                                    delete next[item.id];
                                    return next;
                                  });
                                }, 1800);
                              }
                            })
                          : handlePush(item.id, item.text)
                      }
                      className={`inline-flex items-center gap-1 px-3 py-1.5 rounded-full text-xs font-semibold transition-all ${
                        isSent
                          ? 'bg-status-lan/25 border border-status-lan/50 text-status-lan btn-confirmed'
                          : 'bg-dark-primary/20 border border-dark-primary/50 text-dark-primary hover:bg-dark-primary/30'
                      }`}
                    >
                      {isSent ? <Check className="w-3.5 h-3.5" /> : <Send className="w-3 h-3" />}
                      {isSent ? 'Sent ✓' : 'Push'}
                    </button>
                    <button
                      type="button"
                      aria-label="Delete clipboard entry"
                      onClick={() => onDeleteItem(item.id)}
                      className="p-1.5 rounded-full text-dark-on-surface-variant/70 hover:text-red-400 hover:bg-red-500/10 transition-colors"
                    >
                      <Trash2 className="w-3.5 h-3.5" />
                    </button>
                  </div>
                </div>
              );
            })
          )}
        </div>
      </div>
    </dialog>
  );
}
