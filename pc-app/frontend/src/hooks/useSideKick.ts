import { useCallback, useEffect, useRef, useState } from 'react';
import type {
  AutomationRule,
  AutomationTarget,
  AutomationTriggerType,
  ClipboardItem,
  CustomRule,
  DiagnosticCheck,
  FileTransferItem,
  PhoneNotification,
  PinnedItem,
  QrPairingData,
  QueuedCommand,
  RoutingMode,
  SideKickStatus,
  TimelineEvent,
} from '../types';

export function useSideKick() {
  const [status, setStatus] = useState<SideKickStatus | null>(null);
  const [timeline, setTimeline] = useState<TimelineEvent[]>([]);
  const [pinned, setPinned] = useState<PinnedItem[]>([]);
  const [automations, setAutomations] = useState<AutomationRule[]>([]);
  const [customRules, setCustomRules] = useState<CustomRule[]>([]);
  const [queuedCommands, setQueuedCommands] = useState<QueuedCommand[]>([]);
  const [fileTransfers, setFileTransfers] = useState<FileTransferItem[]>([]);
  const [notifications, setNotifications] = useState<PhoneNotification[]>([]);
  const [clipboardItems, setClipboardItems] = useState<ClipboardItem[]>([]);
  const [qr, setQr] = useState<QrPairingData | null>(null);
  const [toast, setToast] = useState<string | null>(null);
  const [sendingCommand, setSendingCommand] = useState(false);
  const [killing, setKilling] = useState(false);
  const [killSignal, setKillSignal] = useState(0);
  const [voiceState, setVoiceState] = useState<'idle' | 'listening' | 'transcribing'>('idle');
  const [lastVoiceResult, setLastVoiceResult] = useState<{
    seq: number;
    ok: boolean;
    transcript?: string;
    engine?: string;
    error?: string;
  } | null>(null);
  const wsRef = useRef<WebSocket | null>(null);
  const toastTimer = useRef<number | null>(null);
  const commandAbortRef = useRef<AbortController | null>(null);
  const voiceSeqRef = useRef(0);

  const showToast = useCallback((msg: string) => {
    setToast(msg);
    if (toastTimer.current) window.clearTimeout(toastTimer.current);
    toastTimer.current = window.setTimeout(() => setToast(null), 2800);
  }, []);

  const fetchInitial = useCallback(async () => {
    try {
      const [statusRes, timeRes, pinnedRes, qrRes, notifRes, autoRes, filesRes, rulesRes, queueRes] = await Promise.all([
        fetch('/api/status'),
        fetch('/api/timeline'),
        fetch('/api/pinned'),
        fetch('/api/pairing/qr'),
        fetch('/api/notifications'),
        fetch('/api/automations'),
        fetch('/api/files'),
        fetch('/api/rules'),
        fetch('/api/queue'),
      ]);
      if (statusRes.ok) setStatus(await statusRes.json());
      if (timeRes.ok) {
        const data = await timeRes.json();
        setTimeline(data.items ?? []);
      }
      if (pinnedRes.ok) {
        const data = await pinnedRes.json();
        setPinned(data.items ?? []);
      }
      if (qrRes.ok) setQr(await qrRes.json());
      if (notifRes.ok) {
        const data = await notifRes.json();
        setNotifications(data.items ?? []);
      }
      if (autoRes.ok) {
        const data = await autoRes.json();
        setAutomations(data.items ?? []);
      }
      if (filesRes.ok) {
        const data = await filesRes.json();
        setFileTransfers(data.items ?? []);
      }
      if (rulesRes.ok) {
        const data = await rulesRes.json();
        setCustomRules(data.items ?? []);
      }
      if (queueRes.ok) {
        const data = await queueRes.json();
        setQueuedCommands(data.items ?? []);
      }
    } catch {
      showToast('Backend unreachable — waiting for SideKick server...');
    }
  }, [showToast]);

  useEffect(() => {
    fetchInitial();

    let closed = false;
    let reconnectTimer: number | null = null;

    const connect = () => {
      const proto = window.location.protocol === 'https:' ? 'wss' : 'ws';
      const ws = new WebSocket(`${proto}://${window.location.host}/ws/ui`);
      wsRef.current = ws;

      ws.onmessage = (evt) => {
        try {
          const frame = JSON.parse(evt.data);
          if (frame.type === 'state_snapshot') {
            setStatus(frame.payload);
          } else if (frame.type === 'timeline_upsert') {
            const incoming = frame.payload as TimelineEvent;
            setTimeline((prev) => {
              const filtered = prev.filter((item) => item.id !== incoming.id);
              return [incoming, ...filtered].sort((a, b) => b.ts - a.ts);
            });
          } else if (frame.type === 'timeline_sync_all') {
            const items = (frame.payload?.items ?? []) as TimelineEvent[];
            setTimeline(items);
          } else if (frame.type === 'timeline_delete') {
            const id = String(frame.payload?.id || '');
            if (id) setTimeline((prev) => prev.filter((item) => item.id !== id));
          } else if (frame.type === 'timeline_clear') {
            setTimeline([]);
          } else if (frame.type === 'quick_note') {
            const note = frame.payload as PinnedItem;
            setPinned((prev) => [note, ...prev.filter((i) => i.id !== note.id)]);
          } else if (frame.type === 'clipboard_push') {
            showToast('Clipboard synced from phone');
          } else if (frame.type === 'notifications_sync') {
            setNotifications((frame.payload?.items ?? []) as PhoneNotification[]);
          } else if (frame.type === 'automations_sync') {
            setAutomations((frame.payload?.items ?? []) as AutomationRule[]);
          } else if (frame.type === 'custom_rules_sync') {
            setCustomRules((frame.payload?.items ?? []) as CustomRule[]);
          } else if (frame.type === 'queue_sync') {
            setQueuedCommands((frame.payload?.items ?? []) as QueuedCommand[]);
          } else if (frame.type === 'pinned_sync') {
            setPinned((frame.payload?.items ?? []) as PinnedItem[]);
          } else if (frame.type === 'files_sync') {
            setFileTransfers((frame.payload?.items ?? []) as FileTransferItem[]);
          } else if (frame.type === 'toast') {
            if (frame.payload?.message) showToast(String(frame.payload.message));
          } else if (frame.type === 'kill_switch') {
            setKillSignal((n) => n + 1);
            setVoiceState('idle');
            showToast('Stop / Kill Switch activated');
          } else if (frame.type === 'voice_state') {
            const st = String(frame.payload?.state || 'idle');
            if (st === 'listening' || st === 'transcribing' || st === 'idle') {
              setVoiceState(st);
            }
          } else if (frame.type === 'voice_result') {
            voiceSeqRef.current += 1;
            setLastVoiceResult({
              seq: voiceSeqRef.current,
              ok: Boolean(frame.payload?.ok),
              transcript: frame.payload?.transcript,
              engine: frame.payload?.engine,
              error: frame.payload?.error,
            });
          }
        } catch {
          // Ignore malformed WS frames.
        }
      };

      ws.onclose = () => {
        if (!closed) {
          reconnectTimer = window.setTimeout(connect, 2000);
        }
      };
    };

    connect();
    return () => {
      closed = true;
      if (reconnectTimer) window.clearTimeout(reconnectTimer);
      wsRef.current?.close();
    };
  }, [fetchInitial, showToast]);

  const sendCommand = useCallback(
    async (transcript: string, dryRun?: boolean): Promise<boolean> => {
      commandAbortRef.current?.abort();
      const controller = new AbortController();
      commandAbortRef.current = controller;
      setSendingCommand(true);
      try {
        const res = await fetch('/api/command', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ transcript, dry_run: dryRun, source: 'pc' }),
          signal: controller.signal,
        });
        if (res.ok) {
          const data = await res.json();
          if (data.aborted) {
            showToast('Command cancelled');
            return false;
          }
          const tier = data.event?.ai_tier;
          if (dryRun) {
            showToast('Dry-run preview created');
          } else if (data.awaiting_pc_approval) {
            showToast('Review & approve on PC before sending');
          } else if (data.dispatched_to_phone) {
            showToast(`Sent to phone (${tier})`);
          } else {
            showToast(`Answered via ${tier}`);
          }
          return true;
        }
        showToast('Failed to send command');
        return false;
      } catch (err) {
        if (err instanceof DOMException && err.name === 'AbortError') {
          return false;
        }
        showToast('Failed to reach SideKick backend');
        return false;
      } finally {
        if (commandAbortRef.current === controller) {
          commandAbortRef.current = null;
          setSendingCommand(false);
        }
      }
    },
    [showToast],
  );

  const fetchClipboardHistory = useCallback(async (refreshWin = true): Promise<ClipboardItem[]> => {
    try {
      const res = await fetch(`/api/clipboard/history?refresh_win=${refreshWin ? 'true' : 'false'}`);
      if (!res.ok) return [];
      const data = await res.json();
      const items = (data.items ?? []) as ClipboardItem[];
      setClipboardItems(items);
      return items;
    } catch {
      return [];
    }
  }, []);

  const deleteClipboardItem = useCallback(async (id: string) => {
    const res = await fetch(`/api/clipboard/history/${id}`, { method: 'DELETE' });
    if (res.ok) {
      setClipboardItems((prev) => prev.filter((item) => item.id !== id));
    }
  }, []);

  const pushClipboard = useCallback(
    async (explicitText?: string): Promise<boolean> => {
      try {
        const res = await fetch('/api/clipboard/push', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ text: explicitText || null, source_device: 'pc' }),
        });
        if (res.ok) {
          const data = await res.json();
          showToast(
            data.delivered ? `Clipboard pushed (${data.length} chars)` : 'Phone offline — clipboard queued',
          );
          return true;
        }
        const err = await res.json().catch(() => ({ detail: 'Clipboard is empty' }));
        showToast(err.detail || 'Clipboard push failed');
        return false;
      } catch {
        showToast('Clipboard push failed');
        return false;
      }
    },
    [showToast],
  );

  const sendQuickNote = useCallback(
    async (title: string, body: string) => {
      const res = await fetch('/api/note/send', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ title, body, is_url: body.startsWith('http://') || body.startsWith('https://') }),
      });
      if (res.ok) {
        const data = await res.json();
        showToast(data.delivered ? 'Quick note sent to phone' : 'Pinned locally (phone offline)');
      } else {
        showToast('Could not send note');
      }
    },
    [showToast],
  );

  const deletePinned = useCallback(async (id: string) => {
    const res = await fetch(`/api/pinned/${id}`, { method: 'DELETE' });
    if (res.ok) {
      setPinned((prev) => prev.filter((item) => item.id !== id));
    }
  }, []);

  const triggerKillSwitch = useCallback(async () => {
    setKilling(true);
    setKillSignal((n) => n + 1);
    commandAbortRef.current?.abort();
    commandAbortRef.current = null;
    setSendingCommand(false);
    try {
      const res = await fetch('/api/kill', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ reason: 'Esc / Kill Switch', source_device: 'pc' }),
      });
      if (res.ok) {
        const timeRes = await fetch('/api/timeline');
        if (timeRes.ok) {
          const data = await timeRes.json();
          setTimeline(data.items ?? []);
        }
        showToast('Stopped — active tasks & mic cancelled');
      }
    } finally {
      window.setTimeout(() => setKilling(false), 350);
    }
  }, [showToast]);

  const deleteTimelineEvent = useCallback(
    async (id: string) => {
      const res = await fetch(`/api/timeline/${id}`, { method: 'DELETE' });
      if (res.ok) {
        setTimeline((prev) => prev.filter((item) => item.id !== id));
        showToast('Removed from timeline');
      }
    },
    [showToast],
  );

  const clearTimeline = useCallback(async () => {
    const res = await fetch('/api/timeline', { method: 'DELETE' });
    if (res.ok) {
      setTimeline([]);
      showToast('Timeline cleared');
    }
  }, [showToast]);

  const approveCommand = useCallback(
    async (eventId: string) => {
      const res = await fetch(`/api/command/${eventId}/approve`, { method: 'POST' });
      if (res.ok) {
        const data = await res.json();
        showToast(data.dispatched_to_phone ? 'Approved — executing on phone' : 'Approved (phone offline)');
      } else {
        showToast('Could not approve command');
      }
    },
    [showToast],
  );

  const cancelCommand = useCallback(
    async (eventId: string) => {
      const res = await fetch(`/api/command/${eventId}/cancel`, { method: 'POST' });
      if (res.ok) {
        showToast('Cancelled on PC');
      }
    },
    [showToast],
  );

  const replyNotification = useCallback(
    async (key: string, message: string, appName: string, sender: string): Promise<boolean> => {
      const res = await fetch('/api/notifications/reply', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ key, message, app_name: appName, sender }),
      });
      if (res.ok) {
        const data = await res.json();
        showToast(data.delivered ? `Reply sent to ${sender || appName}` : 'Phone offline — reply not sent');
        return Boolean(data.delivered);
      }
      showToast('Reply failed');
      return false;
    },
    [showToast],
  );

  const dismissNotification = useCallback(async (key: string) => {
    setNotifications((prev) => prev.filter((n) => n.key !== key));
    await fetch('/api/notifications/dismiss', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ key }),
    });
  }, []);

  const updateSettings = useCallback(
    async (
      patch: Partial<{
        dry_run: boolean;
        routing_mode: RoutingMode;
        hotkey: string;
        lan_endpoint: string;
        lan_model: string;
        cloud1_model: string;
        cloud2_provider: string;
        cloud2_endpoint: string;
        cloud2_model: string;
        notification_toasts_enabled: boolean;
        auto_otp_clipboard: boolean;
        notification_toast_apps: string[];
      }>,
    ) => {
      const res = await fetch('/api/settings', {
        method: 'PATCH',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(patch),
      });
      if (res.ok) {
        const refreshed = await fetch('/api/status');
        if (refreshed.ok) setStatus(await refreshed.json());
        else setStatus(await res.json());
        showToast('Settings saved');
      }
    },
    [showToast],
  );

  const saveSecrets = useCallback(
    async (payload: { gemini_api_key?: string; cloud2_api_key?: string }) => {
      const res = await fetch('/api/secrets', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(payload),
      });
      if (res.ok) {
        const refreshed = await fetch('/api/status');
        if (refreshed.ok) setStatus(await refreshed.json());
        showToast('API key saved securely in Windows Credential Manager');
      }
    },
    [showToast],
  );

  const runDiagnosticsTest = useCallback(async (): Promise<DiagnosticCheck[]> => {
    const res = await fetch('/api/diagnostics/test', { method: 'POST' });
    if (!res.ok) return [];
    const data = await res.json();
    return (data.checks ?? []) as DiagnosticCheck[];
  }, []);

  const rotateQrToken = useCallback(async () => {
    const res = await fetch('/api/pairing/rotate', { method: 'POST' });
    if (res.ok) {
      setQr(await res.json());
      showToast('Pairing token rotated — rescan QR on phone');
    }
  }, [showToast]);

  const createAutomation = useCallback(
    async (payload: {
      name: string;
      target: AutomationTarget;
      trigger_type: AutomationTriggerType;
      trigger_config: Record<string, unknown>;
      action_command: string;
    }): Promise<boolean> => {
      const res = await fetch('/api/automations', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(payload),
      });
      if (res.ok) {
        showToast(`Automation created: ${payload.name}`);
        return true;
      }
      showToast('Failed to create automation');
      return false;
    },
    [showToast],
  );

  const toggleAutomation = useCallback(
    async (id: string, enabled: boolean) => {
      await fetch(`/api/automations/${id}`, {
        method: 'PATCH',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ enabled }),
      });
    },
    [],
  );

  const deleteAutomation = useCallback(
    async (id: string) => {
      const res = await fetch(`/api/automations/${id}`, { method: 'DELETE' });
      if (res.ok) showToast('Automation deleted');
    },
    [showToast],
  );

  const runAutomation = useCallback(
    async (id: string) => {
      const res = await fetch(`/api/automations/${id}/run`, { method: 'POST' });
      if (res.ok) showToast('Automation triggered');
    },
    [showToast],
  );

  const pushClipboardImage = useCallback(
    async (itemId?: string): Promise<boolean> => {
      const res = await fetch('/api/clipboard/push-image', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(itemId ? { item_id: itemId } : {}),
      });
      if (res.ok) {
        const d = await res.json();
        if (d.ok) {
          showToast(d.delivered ? 'Image sent to phone clipboard ✓' : 'Phone offline — image saved');
          return true;
        }
        showToast(d.error || 'No image in clipboard');
        return false;
      }
      showToast('Failed to push image');
      return false;
    },
    [showToast],
  );

  const sendFilesToPhone = useCallback(
    async (files: FileList | File[]): Promise<boolean> => {
      let okAll = true;
      for (const file of Array.from(files)) {
        const fd = new FormData();
        fd.append('file', file);
        const res = await fetch('/api/files/send-to-phone', { method: 'POST', body: fd });
        if (res.ok) {
          showToast(`Sent ${file.name} to phone ✓`);
        } else {
          okAll = false;
          showToast(`Failed to send ${file.name}`);
        }
      }
      return okAll;
    },
    [showToast],
  );

  const openTransfersFolder = useCallback(async () => {
    await fetch('/api/files/open-folder', { method: 'POST' });
  }, []);

  const deleteFileTransfer = useCallback(
    async (id: string) => {
      const res = await fetch(`/api/files/${id}`, { method: 'DELETE' });
      if (res.ok) showToast('Transfer removed');
    },
    [showToast],
  );

  const pinAsLocalRule = useCallback(
    async (phrase: string, planJson: Record<string, unknown>): Promise<boolean> => {
      const res = await fetch('/api/rules/pin', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ phrase, plan_json: planJson, created_by: 'pc' }),
      });
      if (res.ok) {
        showToast('Pinned as instant Local Rule ✓');
        return true;
      }
      showToast('Could not pin rule');
      return false;
    },
    [showToast],
  );

  const deleteCustomRule = useCallback(
    async (id: string) => {
      const res = await fetch(`/api/rules/${id}`, { method: 'DELETE' });
      if (res.ok) showToast('Pinned rule removed');
    },
    [showToast],
  );

  const retryQueuedCommand = useCallback(
    async (id: string) => {
      const res = await fetch(`/api/queue/${id}/retry`, { method: 'POST' });
      if (res.ok) showToast('Retried queued command');
    },
    [showToast],
  );

  const cancelQueuedCommand = useCallback(
    async (id: string) => {
      const res = await fetch(`/api/queue/${id}`, { method: 'DELETE' });
      if (res.ok) showToast('Queued command removed');
    },
    [showToast],
  );

  return {
    status,
    timeline,
    pinned,
    automations,
    customRules,
    queuedCommands,
    fileTransfers,
    notifications,
    clipboardItems,
    qr,
    toast,
    sendingCommand,
    killing,
    killSignal,
    voiceState,
    lastVoiceResult,
    showToast,
    sendCommand,
    fetchClipboardHistory,
    deleteClipboardItem,
    pushClipboard,
    pushClipboardImage,
    sendFilesToPhone,
    openTransfersFolder,
    deleteFileTransfer,
    pinAsLocalRule,
    deleteCustomRule,
    retryQueuedCommand,
    cancelQueuedCommand,
    sendQuickNote,
    deletePinned,
    createAutomation,
    toggleAutomation,
    deleteAutomation,
    runAutomation,
    deleteTimelineEvent,
    clearTimeline,
    approveCommand,
    cancelCommand,
    replyNotification,
    dismissNotification,
    triggerKillSwitch,
    updateSettings,
    saveSecrets,
    runDiagnosticsTest,
    rotateQrToken,
    refreshAll: fetchInitial,
  };
}
