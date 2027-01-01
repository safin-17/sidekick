import { Battery, BatteryCharging, QrCode } from 'lucide-react';
import { TIER_META, type AiTier, type QrPairingData, type SideKickStatus } from '../types';

interface HeroConnectionCardProps {
  status: SideKickStatus | null;
  qr: QrPairingData | null;
  onOpenQr: () => void;
}

export function HeroConnectionCard({ status, qr, onOpenQr }: HeroConnectionCardProps) {
  const isLan = status?.connection_state === 'LAN' && status.phone_connected;
  const isCloud = status?.connection_state === 'CLOUD';
  const tierKey: AiTier = status?.active_tier ?? 'LOCAL_RULE';
  const tierMeta = TIER_META[tierKey] ?? TIER_META.LOCAL_RULE;

  const avail = status?.tier_availability;
  const skippedLaptop = avail && avail.LAPTOP === false && status?.routing_mode === 'AUTO';

  const statusText = isLan
    ? `Connected — LAN ${status?.latency_ms ?? 14}ms`
    : isCloud
      ? 'Cloud Fallback Active'
      : 'Offline';

  const statusClasses = isLan
    ? 'bg-status-lan/20 border-status-lan/45 text-status-lan'
    : isCloud
      ? 'bg-status-cloud/20 border-status-cloud/45 text-status-cloud'
      : 'bg-status-offline/20 border-status-offline/45 text-red-300';

  const dotClasses = isLan
    ? 'bg-status-lan animate-pulse'
    : isCloud
      ? 'bg-status-cloud'
      : 'bg-status-offline';

  const battery = status?.phone?.battery_pct;
  const charging = status?.phone?.is_charging;
  const phoneName = status?.phone?.device_name || 'No phone paired yet';

  return (
    <section aria-label="Paired device status" className="shrink-0">
      <article className="liquid-glass rounded-lg p-4 flex flex-wrap items-center justify-between gap-4">
        <div className="flex flex-col gap-2 min-w-0">
          <div className="flex flex-wrap items-center gap-2">
            <span
              role="status"
              className={`inline-flex items-center gap-2 px-2.5 py-0.5 rounded-full border font-mono text-[11px] tabular-nums ${statusClasses}`}
            >
              <span className={`w-2 h-2 rounded-full ${dotClasses}`} aria-hidden="true" />
              <span>{statusText}</span>
            </span>

            <span
              role="status"
              title={
                skippedLaptop
                  ? `Active tier: ${tierMeta.badge} (Laptop Ollama skipped — unavailable or no model pulled)`
                  : `Active AI tier: ${tierMeta.badge}`
              }
              className={`inline-flex items-center gap-1.5 px-2.5 py-0.5 rounded-full border font-mono text-[11px] ${tierMeta.classes}`}
            >
              <span>{tierMeta.badge}</span>
            </span>

            {skippedLaptop && (
              <span className="inline-flex items-center px-2 py-0.5 rounded-full bg-white/5 border border-white/10 font-mono text-[10px] text-dark-on-surface-variant">
                Laptop skipped
              </span>
            )}

            <span className="inline-flex items-center gap-1 px-2.5 py-0.5 rounded-full bg-dark-surface-container-high/70 border border-white/10 font-mono text-[11px] text-dark-on-surface tabular-nums">
              {charging ? (
                <BatteryCharging className="w-3.5 h-3.5 text-status-lan" />
              ) : (
                <Battery className="w-3.5 h-3.5 text-status-lan" />
              )}
              <span>{battery != null ? `${battery}%` : '—'}</span>
            </span>
          </div>

          <div className="flex flex-wrap items-center gap-1.5 font-mono text-[10px] text-dark-on-surface-variant">
            {status?.last_tier && (
              <span className="px-2 py-0.5 rounded-full bg-black/35 border border-white/10 tabular-nums">
                Last: {(TIER_META[status.last_tier] ?? TIER_META.LOCAL_RULE).badge}
                {status.last_latency_ms ? ` · ${status.last_latency_ms}ms` : ''}
              </span>
            )}
            {status?.quota && (
              <>
                <span className="px-2 py-0.5 rounded-full bg-tier-cloud-one/10 border border-tier-cloud-one/25 text-tier-cloud-one tabular-nums">
                  C1: {Math.max(0, status.quota.cloud1_limit - status.quota.cloud1_used)}/{status.quota.cloud1_limit}
                </span>
                <span className="px-2 py-0.5 rounded-full bg-tier-cloud-two/10 border border-tier-cloud-two/25 text-tier-cloud-two tabular-nums">
                  C2: {Math.max(0, status.quota.cloud2_limit - status.quota.cloud2_used)}/{status.quota.cloud2_limit}
                </span>
              </>
            )}
            {status?.pc_health && (
              <span className="px-2 py-0.5 rounded-full bg-black/35 border border-white/10 tabular-nums">
                PC: {status.pc_health.ac_online ? 'AC' : `${status.pc_health.battery_pct}%`} · RAM {status.pc_health.ram_used_pct}%
              </span>
            )}
          </div>

          <div className="flex flex-col gap-0.5">
            <h1 className="font-display text-2xl font-semibold tracking-tight text-dark-on-surface">
              {phoneName}
            </h1>
            <p className="text-xs text-dark-on-surface-variant">
              Paired with {status?.pc_device_name || 'Windows PC'} ·{' '}
              <span className="font-mono text-[11px] text-dark-primary">
                {status?.lan_ip ?? '—'}:{status?.port ?? 18420}
              </span>
            </p>
          </div>
        </div>

        <div className="flex items-center gap-3 rounded-lg bg-dark-surface-container-lowest/65 border border-white/10 p-2.5">
          <div className="w-14 h-14 rounded-sm bg-slate-50 p-1 flex items-center justify-center shrink-0 overflow-hidden">
            {qr?.qr_data_uri ? (
              <img src={qr.qr_data_uri} alt="QR pairing code" className="w-full h-full object-contain" />
            ) : (
              <QrCode className="w-7 h-7 text-dark-surface" />
            )}
          </div>
          <div className="flex flex-col gap-1">
            <span className="text-xs font-semibold text-dark-on-surface">QR Pairing</span>
            <span className="text-[11px] text-dark-on-surface-variant">Instant LAN handshake</span>
            <button
              type="button"
              onClick={onOpenQr}
              className="self-start px-2.5 py-0.5 rounded-full bg-dark-surface-container-high/80 border border-white/15 text-dark-primary text-[11px] font-semibold hover:bg-dark-surface-container-highest transition-colors"
            >
              Show Full QR
            </button>
          </div>
        </div>
      </article>
    </section>
  );
}
