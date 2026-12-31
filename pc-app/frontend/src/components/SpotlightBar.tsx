import { useEffect, useRef, useState } from 'react';
import { Mic, Send, Loader2, X } from 'lucide-react';

interface SpotlightBarProps {
  onSubmitCommand: (transcript: string, dryRun?: boolean) => Promise<boolean>;
}

export function SpotlightBar({ onSubmitCommand }: SpotlightBarProps) {
  const [text, setText] = useState('');
  const [listening, setListening] = useState(false);
  const [sending, setSending] = useState(false);
  const [statusText, setStatusText] = useState('Ctrl+Alt+Space · Enter to send · Esc to hide');
  const inputRef = useRef<HTMLInputElement | null>(null);

  const hideSpotlight = () => {
    setListening(false);
    setSending(false);
    window.pywebview?.api?.hide_spotlight?.();
  };

  useEffect(() => {
    const focusInput = () => {
      setText('');
      setSending(false);
      setStatusText('Ctrl+Alt+Space · Enter to send · Esc to hide');
      window.setTimeout(() => inputRef.current?.focus(), 40);
    };
    focusInput();
    window.addEventListener('sidekick-spotlight-open', focusInput);
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') {
        e.preventDefault();
        hideSpotlight();
      }
    };
    window.addEventListener('keydown', onKey);
    return () => {
      window.removeEventListener('sidekick-spotlight-open', focusInput);
      window.removeEventListener('keydown', onKey);
    };
  }, []);

  const toggleMic = async () => {
    if (!listening) {
      const res = await fetch('/api/voice/start', { method: 'POST' }).catch(() => null);
      if (res && res.ok) {
        setListening(true);
        setStatusText('Listening... click mic to finish');
      } else {
        setStatusText('Mic unavailable');
      }
      return;
    }
    setListening(false);
    setSending(true);
    setStatusText('Transcribing...');
    try {
      const res = await fetch('/api/voice/stop', { method: 'POST' });
      const data = await res.json();
      if (data.ok && data.transcript) {
        setText(data.transcript);
        setStatusText(`Heard: ${data.transcript}`);
        await onSubmitCommand(String(data.transcript), false);
        setStatusText('Sent ✓');
        window.setTimeout(hideSpotlight, 550);
      } else {
        setStatusText(data.error || 'No speech heard');
      }
    } finally {
      setSending(false);
    }
  };

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    const clean = text.trim();
    if (!clean || sending) return;
    setSending(true);
    setStatusText('Sending...');
    try {
      await onSubmitCommand(clean, false);
      setStatusText('Sent ✓');
      setText('');
      window.setTimeout(hideSpotlight, 500);
    } finally {
      setSending(false);
    }
  };

  return (
    <div className="h-screen w-screen overflow-hidden liquid-wallpaper flex items-center justify-center p-2">
      <form
        onSubmit={handleSubmit}
        className="w-full h-full liquid-glass-elevated rounded-2xl px-3.5 py-2.5 flex flex-col justify-center gap-1.5 border border-dark-primary/40"
      >
        <div className="flex items-center gap-2.5">
          <button
            type="button"
            onClick={toggleMic}
            className={`w-10 h-10 rounded-full shrink-0 flex items-center justify-center ${
              listening ? 'liquid-glass-crimson text-white' : 'liquid-orb text-dark-on-primary'
            }`}
          >
            {sending ? <Loader2 className="w-4 h-4 animate-spin" /> : <Mic className="w-4 h-4" />}
          </button>
          <input
            ref={inputRef}
            type="text"
            value={text}
            onChange={(e) => setText(e.target.value)}
            placeholder="Ask SideKick anything..."
            className="flex-1 bg-transparent border-0 text-base text-dark-on-surface placeholder:text-slate-400 focus:outline-none"
          />
          <button
            type="submit"
            disabled={!text.trim() || sending}
            className="liquid-orb px-3 py-1.5 rounded-full text-dark-on-primary text-xs font-semibold inline-flex items-center gap-1 disabled:opacity-50"
          >
            <Send className="w-3.5 h-3.5" />
          </button>
          <button
            type="button"
            onClick={hideSpotlight}
            aria-label="Hide Spotlight"
            className="p-1.5 rounded-full text-dark-on-surface-variant hover:text-white hover:bg-white/10"
          >
            <X className="w-4 h-4" />
          </button>
        </div>
        <p className="text-[10px] font-mono text-dark-on-surface-variant pl-12 truncate">{statusText}</p>
      </form>
    </div>
  );
}
