import { useEffect, useRef, useState } from 'react';
import { Mic, Send, Loader2, X, Check } from 'lucide-react';

interface SpotlightBarProps {
  voiceState: 'idle' | 'listening' | 'transcribing';
  lastVoiceResult: {
    seq: number;
    ok: boolean;
    transcript?: string;
    engine?: string;
    error?: string;
  } | null;
  onSubmitCommand: (transcript: string, dryRun?: boolean) => Promise<boolean>;
}

export function SpotlightBar({ voiceState, lastVoiceResult, onSubmitCommand }: SpotlightBarProps) {
  const [text, setText] = useState('');
  const [listening, setListening] = useState(false);
  const [sending, setSending] = useState(false);
  const [sentOk, setSentOk] = useState(false);
  const [statusText, setStatusText] = useState('Starting voice...');
  const inputRef = useRef<HTMLInputElement | null>(null);
  const lastSeqRef = useRef<number>(lastVoiceResult?.seq ?? 0);

  const cancelVoice = () => {
    fetch('/api/voice/cancel', { method: 'POST' }).catch(() => {});
    setListening(false);
  };

  const hideSpotlight = () => {
    cancelVoice();
    setSending(false);
    setSentOk(false);
    window.pywebview?.api?.hide_spotlight?.();
  };

  const startVoice = async () => {
    const res = await fetch('/api/voice/start', { method: 'POST' }).catch(() => null);
    if (res && res.ok) {
      setListening(true);
      setStatusText('Listening... pause to send automatically');
    } else {
      setListening(false);
      setStatusText('Type a command or click mic');
    }
  };

  useEffect(() => {
    const activate = () => {
      setText('');
      setSending(false);
      setSentOk(false);
      setStatusText('Starting voice...');
      window.setTimeout(() => inputRef.current?.focus(), 40);
      startVoice();
    };
    activate();
    window.addEventListener('sidekick-spotlight-open', activate);
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') {
        e.preventDefault();
        hideSpotlight();
      }
    };
    window.addEventListener('keydown', onKey);
    return () => {
      window.removeEventListener('sidekick-spotlight-open', activate);
      window.removeEventListener('keydown', onKey);
    };
  }, []);

  useEffect(() => {
    if (voiceState === 'transcribing') {
      setListening(false);
      setSending(true);
      setStatusText('Transcribing...');
    } else if (voiceState === 'listening') {
      setListening(true);
    }
  }, [voiceState]);

  useEffect(() => {
    if (!lastVoiceResult || lastVoiceResult.seq === lastSeqRef.current) return;
    lastSeqRef.current = lastVoiceResult.seq;
    setListening(false);
    if (lastVoiceResult.ok && lastVoiceResult.transcript) {
      const heard = lastVoiceResult.transcript.trim();
      setText(heard);
      setSending(true);
      setStatusText(`Heard: ${heard}`);
      onSubmitCommand(heard, false).then((ok) => {
        setSending(false);
        if (ok) {
          setSentOk(true);
          setStatusText('Sent ✓');
          window.setTimeout(hideSpotlight, 650);
        } else {
          setStatusText('Could not send — press Enter to retry');
        }
      });
    } else if (lastVoiceResult.error) {
      setSending(false);
      setStatusText(lastVoiceResult.error);
    }
  }, [lastVoiceResult, onSubmitCommand]);

  const toggleMic = async () => {
    if (!listening) {
      await startVoice();
      return;
    }
    setListening(false);
    setSending(true);
    setStatusText('Transcribing...');
    try {
      const res = await fetch('/api/voice/stop', { method: 'POST' });
      const data = await res.json();
      if (data.ok && data.transcript) {
        const heard = String(data.transcript).trim();
        setText(heard);
        await onSubmitCommand(heard, false);
        setSentOk(true);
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
    if (listening) cancelVoice();
    setSending(true);
    setStatusText('Sending...');
    try {
      await onSubmitCommand(clean, false);
      setSentOk(true);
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
        className={`w-full h-full liquid-glass-elevated rounded-2xl px-3.5 py-2.5 flex flex-col justify-center gap-1.5 border transition-colors ${
          sentOk ? 'border-status-lan/60 btn-confirmed' : listening ? 'border-dark-primary/70' : 'border-white/20'
        }`}
      >
        <div className="flex items-center gap-2.5">
          <button
            type="button"
            onClick={toggleMic}
            aria-label={listening ? 'Stop and send voice' : 'Start voice input'}
            className={`w-10 h-10 rounded-full shrink-0 flex items-center justify-center ${
              sentOk
                ? 'bg-status-lan/30 border border-status-lan/60 text-status-lan'
                : listening
                  ? 'liquid-glass-crimson text-white animate-pulse'
                  : 'liquid-orb text-dark-on-primary'
            }`}
          >
            {sending ? (
              <Loader2 className="w-4 h-4 animate-spin" />
            ) : sentOk ? (
              <Check className="w-4 h-4" />
            ) : (
              <Mic className="w-4 h-4" />
            )}
          </button>
          <input
            ref={inputRef}
            type="text"
            value={text}
            onChange={(e) => {
              if (listening) cancelVoice();
              setText(e.target.value);
            }}
            placeholder={listening ? 'Listening... or start typing' : 'Ask SideKick anything...'}
            className="flex-1 bg-transparent border-0 text-base text-dark-on-surface placeholder:text-slate-400 focus:outline-none"
          />
          <button
            type="submit"
            disabled={!text.trim() || sending}
            className="liquid-orb px-3 py-1.5 rounded-full text-dark-on-primary text-xs font-semibold inline-flex items-center gap-1 disabled:opacity-50"
          >
            {sentOk ? <Check className="w-3.5 h-3.5" /> : <Send className="w-3.5 h-3.5" />}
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
        <p className={`text-[10px] font-mono pl-12 truncate ${sentOk ? 'text-status-lan' : 'text-dark-on-surface-variant'}`}>
          {statusText}
        </p>
      </form>
    </div>
  );
}
