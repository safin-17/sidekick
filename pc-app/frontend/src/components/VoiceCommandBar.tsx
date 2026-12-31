import { useEffect, useRef, useState } from 'react';
import { Mic, Square, Loader2 } from 'lucide-react';

interface VoiceResultEvent {
  seq: number;
  ok: boolean;
  transcript?: string;
  engine?: string;
  error?: string;
}

interface VoiceCommandBarProps {
  hotkey: string;
  dryRun: boolean;
  sending?: boolean;
  killSignal?: number;
  voiceState?: 'idle' | 'listening' | 'transcribing';
  lastVoiceResult?: VoiceResultEvent | null;
  onToggleDryRun: (value: boolean) => void;
  onSubmitCommand: (transcript: string, dryRun: boolean) => Promise<boolean>;
  onNotify: (msg: string) => void;
}

export function VoiceCommandBar({
  hotkey,
  dryRun,
  sending = false,
  killSignal = 0,
  voiceState = 'idle',
  lastVoiceResult = null,
  onToggleDryRun,
  onSubmitCommand,
  onNotify,
}: VoiceCommandBarProps) {
  const [text, setText] = useState('');
  const [listening, setListening] = useState(false);
  const [transcribing, setTranscribing] = useState(false);
  const handledSeqRef = useRef(0);

  // Immediately reset local mic/transcribing UI whenever Kill Switch fires.
  useEffect(() => {
    if (killSignal > 0) {
      setListening(false);
      setTranscribing(false);
    }
  }, [killSignal]);

  // Sync live backend voice state (auto-stop silence detection -> transcribing -> idle).
  useEffect(() => {
    if (voiceState === 'listening') {
      setListening(true);
      setTranscribing(false);
    } else if (voiceState === 'transcribing') {
      setListening(false);
      setTranscribing(true);
    } else {
      setListening(false);
      setTranscribing(false);
    }
  }, [voiceState]);

  // Auto-submit transcribed speech when backend auto-stop completes.
  useEffect(() => {
    if (!lastVoiceResult || lastVoiceResult.seq === handledSeqRef.current) return;
    handledSeqRef.current = lastVoiceResult.seq;
    setListening(false);
    setTranscribing(false);
    if (lastVoiceResult.ok && lastVoiceResult.transcript) {
      const spoken = lastVoiceResult.transcript.trim();
      setText(spoken);
      onNotify(`Heard: ${spoken}`);
      onSubmitCommand(spoken, dryRun).then((ok) => {
        if (ok) setText('');
      });
    } else if (lastVoiceResult.error) {
      onNotify(lastVoiceResult.error);
    }
  }, [lastVoiceResult, dryRun, onNotify, onSubmitCommand]);

  const toggleMic = async () => {
    if (transcribing) return;

    if (!listening) {
      try {
        const res = await fetch('/api/voice/start', { method: 'POST' });
        const data = await res.json();
        if (!data.ok) {
          onNotify(data.error || 'Could not start microphone');
          return;
        }
        setListening(true);
        onNotify('Listening... auto-stops when you finish speaking');
      } catch {
        onNotify('Voice backend unavailable');
      }
      return;
    }

    setListening(false);
    setTranscribing(true);
    try {
      const res = await fetch('/api/voice/stop', { method: 'POST' });
      const data = await res.json();
      if (data.ok && data.transcript) {
        const spoken = String(data.transcript).trim();
        setText(spoken);
        onNotify(`Heard: ${spoken}`);
        const ok = await onSubmitCommand(spoken, dryRun);
        if (ok) setText('');
      } else {
        onNotify(data.error || 'Could not transcribe speech');
      }
    } catch {
      onNotify('Transcription failed');
    } finally {
      setTranscribing(false);
    }
  };

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    const trimmed = text.trim();
    if (!trimmed || sending) return;
    const ok = await onSubmitCommand(trimmed, dryRun);
    if (ok) {
      setText('');
    }
  };

  return (
    <section aria-label="Whisper voice command bar" className="shrink-0">
      <form
        onSubmit={handleSubmit}
        className="liquid-glass-elevated rounded-xl p-3.5 flex flex-col gap-2.5"
      >
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div className="flex flex-wrap items-center gap-2">
            <Mic className="w-4 h-4 text-dark-primary" />
            <h2 className="text-xs font-semibold text-dark-on-surface">
              {listening
                ? 'Listening... (auto-stops on pause)'
                : transcribing
                  ? 'Transcribing...'
                  : 'Push-to-Talk Whisper'}
            </h2>
            <span className="px-2 py-0.5 rounded-full bg-dark-surface-container-lowest/70 border border-white/15 font-mono text-[10px] text-dark-primary">
              {hotkey}
            </span>
          </div>

          <label className="inline-flex items-center gap-2 cursor-pointer select-none">
            <span className="text-[11px] font-semibold text-dark-on-surface-variant">Dry-Run</span>
            <input
              type="checkbox"
              checked={dryRun}
              onChange={(e) => onToggleDryRun(e.target.checked)}
              className="sr-only peer"
            />
            <span className="relative inline-flex h-5 w-10 rounded-full bg-dark-surface-container-highest border border-white/10 transition-colors peer-checked:bg-dark-primary/35 peer-checked:border-dark-primary/60 after:content-[''] after:absolute after:top-0.5 after:left-0.5 after:w-4 after:h-4 after:rounded-full after:bg-slate-300 after:transition-transform peer-checked:after:translate-x-5 peer-checked:after:bg-dark-primary" />
          </label>
        </div>

        <div className="flex flex-wrap md:flex-nowrap items-center gap-2.5">
          <button
            type="button"
            onClick={toggleMic}
            disabled={transcribing}
            aria-label={listening ? 'Stop listening and transcribe' : 'Start microphone recording'}
            className={`w-11 h-11 shrink-0 rounded-full flex items-center justify-center transition-all active:scale-95 ${
              listening
                ? 'liquid-glass-crimson text-white ring-4 ring-red-400/35 scale-105'
                : 'liquid-orb text-dark-on-primary'
            }`}
          >
            {transcribing ? (
              <Loader2 className="w-5 h-5 animate-spin" />
            ) : listening ? (
              <Square className="w-4 h-4 fill-current" />
            ) : (
              <Mic className="w-5 h-5" />
            )}
          </button>

          <div className="flex items-center gap-1 px-0.5 h-8" aria-hidden="true">
            {[3, 6, 8, 4, 7, 3].map((h, i) => (
              <span
                key={i}
                style={{ height: `${h * 3}px` }}
                className={`w-1 rounded-full transition-all ${
                  listening ? 'bg-red-400 animate-pulse' : 'bg-dark-primary/55'
                }`}
              />
            ))}
          </div>

          <div className="flex-1 rounded-full bg-dark-surface-container-lowest/70 border border-white/15 px-3.5 py-2 focus-within:border-dark-primary/60">
            <label htmlFor="desktop-command" className="sr-only">
              Editable command input
            </label>
            <input
              id="desktop-command"
              type="text"
              value={text}
              onChange={(e) => setText(e.target.value)}
              placeholder="Click mic to speak (auto-sends), or type a command..."
              className="w-full bg-transparent border-0 p-0 text-sm text-dark-on-surface placeholder:text-slate-500 focus:outline-none"
            />
          </div>

          <button
            type="submit"
            disabled={sending || !text.trim()}
            className="liquid-orb inline-flex items-center gap-1.5 px-4 py-2 rounded-full text-dark-on-primary text-xs font-semibold shrink-0 transition-transform active:scale-95 disabled:opacity-60"
          >
            {sending && <Loader2 className="w-3.5 h-3.5 animate-spin" />}
            {sending ? 'Routing...' : 'Send'}
          </button>
        </div>
      </form>
    </section>
  );
}

