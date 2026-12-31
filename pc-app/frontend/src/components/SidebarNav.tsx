import { Home, Bell, History, LayoutGrid, Settings, OctagonX } from 'lucide-react';
import type { NavTab } from '../types';

interface SidebarNavProps {
  activeTab: NavTab;
  killing?: boolean;
  notificationCount?: number;
  phoneConnected?: boolean;
  latencyMs?: number | null;
  remoteHost?: string | null;
  onSelectTab: (tab: NavTab) => void;
  onKillSwitch: () => void;
}

const NAV_ITEMS: { id: NavTab; label: string; icon: typeof Home }[] = [
  { id: 'home', label: 'Home', icon: Home },
  { id: 'notifications', label: 'Notifications', icon: Bell },
  { id: 'activity', label: 'Activity', icon: History },
  { id: 'widgets', label: 'Widgets & Rules', icon: LayoutGrid },
  { id: 'settings', label: 'Settings', icon: Settings },
];

export function SidebarNav({
  activeTab,
  killing = false,
  notificationCount = 0,
  phoneConnected = false,
  latencyMs = null,
  remoteHost = null,
  onSelectTab,
  onKillSwitch,
}: SidebarNavProps) {
  return (
    <aside className="flex w-56 shrink-0 p-3 flex-col min-h-0">
      <div className="liquid-glass-elevated rounded-xl p-3 flex-1 flex flex-col justify-between gap-4 min-h-0">
        <div className="flex flex-col gap-3">
          <div className="px-1.5 flex items-center gap-2.5 pb-2 border-b border-white/10">
            <img src="/icon.png" alt="SideKick" className="w-7 h-7 object-contain shrink-0" />
            <div className="min-w-0">
              <p className="font-headline text-sm font-semibold text-dark-on-surface leading-tight truncate">
                SideKick
              </p>
              <p className="font-mono text-[10px] text-dark-on-surface-variant truncate">
                v1.6.0 · {phoneConnected ? `LAN ${latencyMs ?? 14}ms` : remoteHost ? 'VPN Ready' : 'Waiting'}
              </p>
            </div>
          </div>

          <nav aria-label="Desktop navigation" className="flex flex-col gap-1">
            {NAV_ITEMS.map(({ id, label, icon: Icon }) => {
              const active = activeTab === id;
              return (
                <button
                  key={id}
                  type="button"
                  aria-current={active ? 'page' : undefined}
                  onClick={() => onSelectTab(id)}
                  className={`flex items-center justify-between gap-2 px-3 py-2 rounded-full text-[13px] font-semibold transition-all duration-150 ${
                    active
                      ? 'bg-dark-primary/20 text-dark-primary border border-dark-primary/40 shadow-[inset_0_1px_0_rgba(255,255,255,0.18)]'
                      : 'text-dark-on-surface-variant border border-transparent hover:bg-dark-surface-container-high/50 hover:text-dark-on-surface'
                  }`}
                >
                  <span className="inline-flex items-center gap-2.5 min-w-0">
                    <Icon className="w-4 h-4 shrink-0" />
                    <span className="truncate">{label}</span>
                  </span>
                  {id === 'notifications' && notificationCount > 0 && (
                    <span className="px-1.5 py-0.5 rounded-full bg-dark-primary/25 border border-dark-primary/50 font-mono text-[10px] text-dark-primary leading-none shrink-0">
                      {notificationCount}
                    </span>
                  )}
                </button>
              );
            })}
          </nav>
        </div>

        <div className="pt-3 border-t border-white/10">
          <button
            type="button"
            onClick={onKillSwitch}
            className={`liquid-glass-crimson w-full inline-flex items-center justify-between gap-2 px-3 py-2 rounded-full text-on-status-offline text-[12px] font-semibold transition-all hover:opacity-90 active:scale-[0.98] ${
              killing ? 'ring-2 ring-red-300/80 scale-[0.98]' : ''
            }`}
          >
            <span className="inline-flex items-center gap-1.5 whitespace-nowrap">
              <OctagonX className={`w-4 h-4 shrink-0 ${killing ? 'animate-pulse' : ''}`} />
              <span>{killing ? 'Stopping...' : 'Kill Switch'}</span>
            </span>
            <span className="px-2 py-0.5 rounded-full bg-black/35 font-mono text-[10px] shrink-0">
              Esc
            </span>
          </button>
        </div>
      </div>
    </aside>
  );
}
