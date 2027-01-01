export type AiTier =
  | 'LOCAL_RULE'
  | 'LAPTOP'
  | 'CLOUD_1'
  | 'CLOUD_2'
  | 'PHONE_LOCAL_AI'
  | 'QUEUED';

export type RoutingMode =
  | 'AUTO'
  | 'LAPTOP_ONLY'
  | 'CLOUD_ONLY'
  | 'PHONE_LOCAL_ONLY'
  | 'OFFLINE_RULES_ONLY';

export interface StepStatus {
  label: string;
  state: 'pending' | 'active' | 'done' | 'error';
  ts: number;
}

export interface TimelineEvent {
  id: string;
  ts: number;
  source: string;
  transcript: string;
  status: string;
  ai_tier: AiTier;
  spoken_reply: string;
  steps_status: StepStatus[];
  plan_json?: Record<string, unknown> | null;
  requires_confirmation: boolean;
  dry_run: boolean;
}

export interface PinnedItem {
  id: string;
  title: string;
  body: string;
  is_url: boolean;
  source_device: string;
  ts: number;
}

export interface PhoneTelemetry {
  device_name: string;
  platform: string;
  battery_pct: number | null;
  is_charging: boolean;
  network_type?: string;
  active_tier?: AiTier;
  last_seen_ts?: number;
}

export interface QuotaStatus {
  cloud1_used: number;
  cloud1_limit: number;
  cloud2_used: number;
  cloud2_limit: number;
}

export interface PcHealthMetrics {
  ac_online: boolean;
  battery_pct: number;
  ram_used_pct: number;
  ollama_online: boolean;
  laptop_llm_recommended: boolean;
  skip_reason: string;
}

export interface CustomRule {
  id: string;
  phrase: string;
  normalized_phrase: string;
  plan_json: Record<string, unknown>;
  created_by: string;
  use_count: number;
  created_ts: number;
}

export interface QueuedCommand {
  id: string;
  transcript: string;
  source: string;
  plan_json?: Record<string, unknown> | null;
  status: 'queued' | 'expired' | 'retried' | 'cancelled';
  reason: string;
  created_ts: number;
  expires_ts: number;
}

export interface SideKickStatus {
  connection_state: 'LAN' | 'CLOUD' | 'OFFLINE';
  phone_connected: boolean;
  phone_locked?: boolean;
  latency_ms: number | null;
  pc_device_name: string;
  lan_ip: string;
  remote_host?: string | null;
  port: number;
  routing_mode: RoutingMode;
  dry_run: boolean;
  hotkey: string;
  lan_endpoint: string;
  lan_model?: string;
  cloud1_provider: string;
  cloud1_model?: string;
  cloud2_provider: string;
  cloud2_endpoint?: string;
  cloud2_model?: string;
  notification_toasts_enabled?: boolean;
  auto_otp_clipboard?: boolean;
  mirror_pc_notifications?: boolean;
  wake_word_enabled?: boolean;
  confirm_before_sending_messages?: boolean;
  notification_toast_apps?: string[];
  notification_count?: number;
  active_progress_count?: number;
  automation_count?: number;
  secrets?: {
    gemini_api_key_set: boolean;
    cloud2_api_key_set: boolean;
  };
  active_tier: AiTier;
  last_tier?: AiTier;
  last_latency_ms?: number;
  quota?: QuotaStatus;
  pc_health?: PcHealthMetrics;
  tier_availability?: Record<AiTier, boolean>;
  ollama_models?: string[];
  phone: PhoneTelemetry;
}

export interface ClipboardItem {
  id: string;
  text: string;
  source: string;
  ts: number;
  item_type?: 'text' | 'image';
  image_url?: string | null;
}

export interface FileTransferItem {
  id: string;
  filename: string;
  size_bytes: number;
  mime_type: string;
  direction: 'pc_to_phone' | 'phone_to_pc';
  ts: number;
}

export interface DiagnosticCheck {
  id: string;
  name: string;
  ok: boolean;
  detail: string;
}

export interface QrPairingData {
  payload: {
    v: number;
    host: string;
    port: number;
    token: string;
    device: string;
  };
  raw: string;
  qr_data_uri: string;
}

export interface NotificationMessage {
  sender: string;
  text: string;
  ts: number;
}

export interface PhoneNotification {
  key: string;
  package_name: string;
  app_name: string;
  app_icon?: string;
  title: string;
  text: string;
  ts: number;
  can_reply: boolean;
  is_ongoing?: boolean;
  is_progress?: boolean;
  progress?: number;
  progress_max?: number;
  indeterminate?: boolean;
  sub_text?: string;
  messages?: NotificationMessage[];
}

export type AutomationTarget = 'pc' | 'phone' | 'both';
export type AutomationTriggerType =
  | 'schedule_daily'
  | 'delay_minutes'
  | 'interval_minutes'
  | 'battery_below'
  | 'battery_above'
  | 'charging_started'
  | 'notification_match'
  | 'phone_connected'
  | 'phone_disconnected'
  | 'manual';

export interface AutomationRule {
  id: string;
  name: string;
  enabled: boolean;
  target: AutomationTarget;
  trigger_type: AutomationTriggerType;
  trigger_config: Record<string, unknown>;
  action_command: string;
  action_steps?: Record<string, unknown>[];
  created_by: string;
  last_run_ts?: number | null;
  run_count: number;
  created_ts: number;
}

export type NavTab = 'home' | 'notifications' | 'activity' | 'widgets' | 'settings';

export const TIER_META: Record<AiTier, { badge: string; classes: string }> = {
  LOCAL_RULE: {
    badge: 'Local Rule',
    classes: 'bg-tier-local-rule/15 border-tier-local-rule/35 text-tier-local-rule',
  },
  LAPTOP: {
    badge: 'Laptop',
    classes: 'bg-tier-laptop/20 border-tier-laptop/50 text-tier-laptop',
  },
  CLOUD_1: {
    badge: 'Cloud 1',
    classes: 'bg-tier-cloud-one/15 border-tier-cloud-one/40 text-tier-cloud-one',
  },
  CLOUD_2: {
    badge: 'Cloud 2',
    classes: 'bg-tier-cloud-two/15 border-tier-cloud-two/40 text-tier-cloud-two',
  },
  PHONE_LOCAL_AI: {
    badge: 'Phone Local AI',
    classes: 'bg-tier-phone-local/15 border-tier-phone-local/40 text-tier-phone-local',
  },
  QUEUED: {
    badge: 'Queued',
    classes: 'bg-tier-queued/15 border-tier-queued/40 text-tier-queued',
  },
};
