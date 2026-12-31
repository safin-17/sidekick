import { ClipboardPaste, FolderSync, Link2 } from 'lucide-react';

interface QuickUtilitiesProps {
  onPushClipboard: () => void;
  onOpenQuickNote: () => void;
  onOpenFiles: () => void;
}

export function QuickUtilities({ onPushClipboard, onOpenQuickNote, onOpenFiles }: QuickUtilitiesProps) {
  return (
    <article className="liquid-glass h-full rounded-xl p-4 flex flex-col gap-3">
      <header className="shrink-0">
        <h2 className="text-sm font-semibold text-dark-on-surface">Quick Utilities</h2>
        <p className="text-xs text-dark-on-surface-variant">Instant PC ↔ Phone handoff</p>
      </header>

      <div className="flex flex-col gap-2.5 flex-1">
        <button
          type="button"
          onClick={onPushClipboard}
          className="liquid-glass-elevated w-full rounded-md p-3.5 flex items-center gap-3 text-left transition-transform duration-150 hover:border-dark-primary/40 active:scale-[0.98]"
        >
          <ClipboardPaste className="w-5 h-5 text-dark-primary shrink-0" />
          <div className="flex flex-col">
            <span className="text-sm font-semibold text-dark-on-surface">Clipboard Push</span>
            <span className="font-mono text-[11px] text-dark-on-surface-variant">Messages, photos &amp; screenshots</span>
          </div>
        </button>

        <button
          type="button"
          onClick={onOpenFiles}
          className="liquid-glass-elevated w-full rounded-md p-3.5 flex items-center gap-3 text-left transition-transform duration-150 hover:border-dark-primary/40 active:scale-[0.98]"
        >
          <FolderSync className="w-5 h-5 text-tier-phone-local shrink-0" />
          <div className="flex flex-col">
            <span className="text-sm font-semibold text-dark-on-surface">Fast File Transfer</span>
            <span className="font-mono text-[11px] text-dark-on-surface-variant">Two-way LAN / VPN drop</span>
          </div>
        </button>

        <button
          type="button"
          onClick={onOpenQuickNote}
          className="liquid-glass-elevated w-full rounded-md p-3.5 flex items-center gap-3 text-left transition-transform duration-150 hover:border-dark-primary/40 active:scale-[0.98]"
        >
          <Link2 className="w-5 h-5 text-dark-primary shrink-0" />
          <div className="flex flex-col">
            <span className="text-sm font-semibold text-dark-on-surface">Quick Note/Link</span>
            <span className="font-mono text-[11px] text-dark-on-surface-variant">Send to Phone</span>
          </div>
        </button>
      </div>
    </article>
  );
}
