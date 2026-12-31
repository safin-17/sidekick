import { useEffect, useRef, useState } from 'react';
import { X, Send } from 'lucide-react';

interface QuickNoteModalProps {
  open: boolean;
  onClose: () => void;
  onSend: (title: string, body: string) => void;
}

export function QuickNoteModal({ open, onClose, onSend }: QuickNoteModalProps) {
  const ref = useRef<HTMLDialogElement>(null);
  const [title, setTitle] = useState('');
  const [body, setBody] = useState('');

  useEffect(() => {
    const dialog = ref.current;
    if (!dialog) return;
    if (open && !dialog.open) {
      dialog.showModal();
    } else if (!open && dialog.open) {
      dialog.close();
    }
  }, [open]);

  const handleSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    if (!title.trim()) return;
    onSend(title.trim(), body.trim());
    setTitle('');
    setBody('');
    onClose();
  };

  return (
    <dialog
      ref={ref}
      aria-labelledby="note-dialog-title"
      onClose={onClose}
      className="bg-transparent p-0 max-w-md w-full rounded-xl"
    >
      <div className="liquid-glass-elevated rounded-xl p-6 text-dark-on-surface flex flex-col gap-4">
        <div className="flex items-center justify-between">
          <h1 id="note-dialog-title" className="font-display text-xl font-semibold">
            Quick Note / Link
          </h1>
          <form method="dialog">
            <button
              type="submit"
              autoFocus
              aria-label="Close quick note dialog"
              className="p-2 rounded-full bg-white/10 hover:bg-white/20 transition-colors"
            >
              <X className="w-4 h-4" />
            </button>
          </form>
        </div>

        <form onSubmit={handleSubmit} className="flex flex-col gap-3">
          <label className="flex flex-col gap-1 text-xs text-dark-on-surface-variant">
            Title
            <input
              type="text"
              required
              value={title}
              onChange={(e) => setTitle(e.target.value)}
              placeholder="e.g., Evening Checklist or Repo Link"
              className="rounded-md bg-black/40 border border-white/15 px-3 py-2 text-sm text-dark-on-surface focus:outline-none focus:border-dark-primary/60"
            />
          </label>
          <label className="flex flex-col gap-1 text-xs text-dark-on-surface-variant">
            Note or URL
            <textarea
              rows={3}
              value={body}
              onChange={(e) => setBody(e.target.value)}
              placeholder="https://... or checklist details"
              className="rounded-md bg-black/40 border border-white/15 px-3 py-2 text-sm text-dark-on-surface focus:outline-none focus:border-dark-primary/60 resize-none"
            />
          </label>

          <div className="flex justify-end gap-2 pt-1">
            <button
              type="button"
              onClick={onClose}
              className="px-4 py-2 rounded-full bg-white/10 text-xs font-semibold hover:bg-white/15"
            >
              Cancel
            </button>
            <button
              type="submit"
              className="liquid-orb inline-flex items-center gap-1.5 px-5 py-2 rounded-full text-dark-on-primary text-xs font-semibold"
            >
              <Send className="w-3.5 h-3.5" />
              Send to Phone
            </button>
          </div>
        </form>
      </div>
    </dialog>
  );
}
