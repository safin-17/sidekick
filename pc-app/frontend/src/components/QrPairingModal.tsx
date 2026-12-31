import { useEffect, useRef } from 'react';
import { RefreshCw, X } from 'lucide-react';
import type { QrPairingData } from '../types';

interface QrPairingModalProps {
  open: boolean;
  qr: QrPairingData | null;
  onClose: () => void;
  onRotate: () => void;
}

export function QrPairingModal({ open, qr, onClose, onRotate }: QrPairingModalProps) {
  const ref = useRef<HTMLDialogElement>(null);

  useEffect(() => {
    const dialog = ref.current;
    if (!dialog) return;
    if (open && !dialog.open) {
      dialog.showModal();
    } else if (!open && dialog.open) {
      dialog.close();
    }
  }, [open]);

  return (
    <dialog
      ref={ref}
      aria-labelledby="qr-dialog-title"
      onClose={onClose}
      className="bg-transparent p-0 max-w-md w-full rounded-xl"
    >
      <div className="liquid-glass-elevated rounded-xl p-6 text-dark-on-surface flex flex-col gap-5">
        <div className="flex items-center justify-between">
          <h1 id="qr-dialog-title" className="font-display text-xl font-semibold">
            Pair Android Phone
          </h1>
          <form method="dialog">
            <button
              type="submit"
              autoFocus
              aria-label="Close QR pairing dialog"
              className="p-2 rounded-full bg-white/10 hover:bg-white/20 transition-colors"
            >
              <X className="w-4 h-4" />
            </button>
          </form>
        </div>

        <p className="text-sm text-dark-on-surface-variant">
          Open SideKick on Android → <strong className="text-dark-on-surface">Settings → Scan PC QR Code</strong> to pair over local Wi-Fi.
        </p>

        <div className="mx-auto rounded-lg bg-slate-50 p-3 shadow-xl">
          {qr?.qr_data_uri ? (
            <img src={qr.qr_data_uri} alt="SideKick pairing QR code" className="w-60 h-60 object-contain" />
          ) : (
            <div className="w-60 h-60 flex items-center justify-center text-slate-600 text-sm">Loading QR...</div>
          )}
        </div>

        {qr?.payload && (
          <div className="rounded-md bg-black/40 border border-white/10 p-3 font-mono text-xs text-dark-on-surface-variant flex flex-col gap-1">
            <div>
              Endpoint: <span className="text-dark-primary">{qr.payload.host}:{qr.payload.port}</span>
            </div>
            <div>
              Device: <span className="text-dark-on-surface">{qr.payload.device}</span>
            </div>
          </div>
        )}

        <div className="flex items-center justify-between gap-3">
          <button
            type="button"
            onClick={onRotate}
            className="inline-flex items-center gap-2 px-4 py-2 rounded-full bg-white/10 border border-white/15 text-xs font-semibold hover:bg-white/15 transition-colors"
          >
            <RefreshCw className="w-3.5 h-3.5" />
            Rotate Token
          </button>
          <form method="dialog">
            <button
              type="submit"
              className="liquid-orb px-5 py-2 rounded-full text-dark-on-primary text-xs font-semibold"
            >
              Done
            </button>
          </form>
        </div>
      </div>
    </dialog>
  );
}
