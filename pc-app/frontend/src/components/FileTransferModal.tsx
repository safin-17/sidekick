import { useEffect, useRef, useState } from 'react';
import { ArrowDownLeft, ArrowUpRight, FolderOpen, Trash2, Upload, X } from 'lucide-react';
import type { FileTransferItem } from '../types';

interface FileTransferModalProps {
  open: boolean;
  items: FileTransferItem[];
  onClose: () => void;
  onSendFiles: (files: FileList | File[]) => Promise<boolean>;
  onOpenFolder: () => void;
  onDelete: (id: string) => void;
}

function formatBytes(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  if (bytes < 1024 * 1024 * 1024) return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
  return `${(bytes / (1024 * 1024 * 1024)).toFixed(2)} GB`;
}

export function FileTransferModal({
  open,
  items,
  onClose,
  onSendFiles,
  onOpenFolder,
  onDelete,
}: FileTransferModalProps) {
  const ref = useRef<HTMLDialogElement>(null);
  const inputRef = useRef<HTMLInputElement>(null);
  const [dragging, setDragging] = useState(false);
  const [uploading, setUploading] = useState(false);

  useEffect(() => {
    const dialog = ref.current;
    if (!dialog) return;
    if (open && !dialog.open) dialog.showModal();
    else if (!open && dialog.open) dialog.close();
  }, [open]);

  const handleFiles = async (files: FileList | File[] | null) => {
    if (!files || files.length === 0) return;
    setUploading(true);
    try {
      await onSendFiles(files);
    } finally {
      setUploading(false);
    }
  };

  return (
    <dialog
      ref={ref}
      aria-labelledby="files-dialog-title"
      onClose={onClose}
      {...({ closedby: 'any' } as Record<string, string>)}
      className="bg-transparent p-0 max-w-2xl w-[92vw] rounded-xl"
    >
      <div className="liquid-glass-elevated rounded-xl p-5 text-dark-on-surface flex flex-col gap-3.5 max-h-[82vh]">
        <div className="flex items-center justify-between gap-2 shrink-0">
          <div>
            <h1 id="files-dialog-title" className="font-display text-lg font-semibold">
              Fast File Transfer
            </h1>
            <p className="text-xs text-dark-on-surface-variant">
              Direct full-speed LAN / VPN streaming between Windows and Android.
            </p>
          </div>
          <div className="flex items-center gap-2 shrink-0">
            <button
              type="button"
              onClick={onOpenFolder}
              className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-full bg-white/10 hover:bg-white/15 border border-white/10 text-xs font-semibold"
            >
              <FolderOpen className="w-3.5 h-3.5" />
              Open Folder
            </button>
            <form method="dialog">
              <button
                type="submit"
                aria-label="Close file transfer dialog"
                className="p-2 rounded-full bg-white/10 hover:bg-white/20"
              >
                <X className="w-4 h-4" />
              </button>
            </form>
          </div>
        </div>

        <div
          onDragOver={(e) => {
            e.preventDefault();
            setDragging(true);
          }}
          onDragLeave={() => setDragging(false)}
          onDrop={(e) => {
            e.preventDefault();
            setDragging(false);
            handleFiles(e.dataTransfer.files);
          }}
          className={`rounded-xl border border-dashed p-6 text-center flex flex-col items-center gap-2 transition-colors ${
            dragging ? 'border-dark-primary bg-dark-primary/15' : 'border-white/20 bg-black/30'
          }`}
        >
          <Upload className={`w-6 h-6 ${uploading ? 'text-tier-phone-local animate-bounce' : 'text-dark-primary'}`} />
          <p className="text-xs font-semibold text-dark-on-surface">
            {uploading ? 'Sending over LAN...' : 'Drop files here to send straight to your phone'}
          </p>
          <input
            ref={inputRef}
            type="file"
            multiple
            className="hidden"
            onChange={(e) => {
              handleFiles(e.target.files);
              e.target.value = '';
            }}
          />
          <button
            type="button"
            disabled={uploading}
            onClick={() => inputRef.current?.click()}
            className="liquid-orb px-4 py-1.5 rounded-full text-dark-on-primary text-xs font-semibold disabled:opacity-50"
          >
            Choose Files
          </button>
        </div>

        <div className="flex-1 min-h-0 overflow-y-auto liquid-scroll flex flex-col gap-2 pr-1">
          {items.length === 0 ? (
            <p className="text-center text-xs text-dark-on-surface-variant py-6">
              No transfers yet. Send a file from PC or tap <strong>Send Files</strong> on your phone.
            </p>
          ) : (
            items.map((item) => {
              const isIncoming = item.direction === 'phone_to_pc';
              return (
                <div
                  key={item.id}
                  className="rounded-lg bg-black/40 border border-white/10 p-3 flex items-center justify-between gap-3"
                >
                  <div className="flex items-center gap-2.5 min-w-0">
                    {isIncoming ? (
                      <ArrowDownLeft className="w-4 h-4 text-tier-phone-local shrink-0" />
                    ) : (
                      <ArrowUpRight className="w-4 h-4 text-dark-primary shrink-0" />
                    )}
                    <div className="min-w-0">
                      <p className="text-xs font-semibold text-dark-on-surface truncate">{item.filename}</p>
                      <p className="font-mono text-[10px] text-dark-on-surface-variant">
                        {isIncoming ? 'Phone → PC' : 'PC → Phone'} · {formatBytes(item.size_bytes)}
                      </p>
                    </div>
                  </div>
                  <button
                    type="button"
                    aria-label={`Delete ${item.filename}`}
                    onClick={() => onDelete(item.id)}
                    className="p-1.5 rounded-full text-dark-on-surface-variant/70 hover:text-red-400 hover:bg-red-500/10 shrink-0"
                  >
                    <Trash2 className="w-3.5 h-3.5" />
                  </button>
                </div>
              );
            })
          )}
        </div>
      </div>
    </dialog>
  );
}
