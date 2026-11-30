import { useCallback, useEffect, useState, type CSSProperties } from 'react';
import { useSession } from '../lib/session';
import {
  TradingOverlay,
  isNativeOverlayAvailable,
  type OverlayPermissionState,
  type SignalMode,
} from '../lib/overlay';
import { API_BASE_URL, isConfiguredServerUrl, mediaUrl } from '../lib/settings';

const EMPTY_PERMISSIONS: OverlayPermissionState = {
  overlay: false,
  notifications: false,
  running: false,
};

function initials(name: string): string {
  return (
    name
      .split(/\s+/)
      .filter(Boolean)
      .slice(0, 2)
      .map((part) => part[0]?.toUpperCase() ?? '')
      .join('') || 'AI'
  );
}

interface ControlHubProps {
  onOpenSettings: () => void;
}

export function ControlHub({ onOpenSettings }: ControlHubProps) {
  const { user, token, settings, config, voiceAlerts, tradeSettings } = useSession();
  const native = isNativeOverlayAvailable();
  const [permissions, setPermissions] = useState<OverlayPermissionState>(EMPTY_PERMISSIONS);
  const [mode, setMode] = useState<SignalMode>('BINARY');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(
    native
      ? null
      : 'The floating widget and screen capture run inside the Android app. This preview shows the app UI only.',
  );

  const appName = config?.app_name || settings.app_name || 'AI Trading Assistant';
  const appIcon = mediaUrl(config?.app_icon_url || settings.app_icon_url);

  const refreshPermissions = useCallback(async () => {
    if (!native) return;
    try {
      setPermissions(await TradingOverlay.checkPermissions());
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Could not read Android permissions.');
    }
  }, [native]);

  useEffect(() => {
    void refreshPermissions();
    if (!native) return undefined;

    const listeners: Array<{ remove: () => Promise<void> }> = [];
    let cancelled = false;

    void (async () => {
      try {
        const stateListener = await TradingOverlay.addListener('overlayState', (payload) => {
          if (cancelled) return;
          setPermissions((current) => ({ ...current, running: payload.running }));
          if (payload.mode) setMode(payload.mode);
        });
        const errorListener = await TradingOverlay.addListener('overlayError', (payload) => {
          if (cancelled) setError(payload.message);
        });
        if (cancelled) {
          void stateListener.remove();
          void errorListener.remove();
          return;
        }
        listeners.push(stateListener, errorListener);
      } catch (err) {
        if (!cancelled) {
          setError(err instanceof Error ? err.message : 'Could not attach overlay listeners.');
        }
      }
    })();

    const onVisible = () => {
      if (document.visibilityState === 'visible') void refreshPermissions();
    };
    document.addEventListener('visibilitychange', onVisible);
    window.addEventListener('focus', onVisible);

    return () => {
      cancelled = true;
      document.removeEventListener('visibilitychange', onVisible);
      window.removeEventListener('focus', onVisible);
      listeners.forEach((listener) => void listener.remove());
    };
  }, [native, refreshPermissions]);

  // Keep a running overlay pointed at the configured backend and current token.
  useEffect(() => {
    if (!native || !permissions.running || !token) return;
    TradingOverlay.updateServerUrl({ serverUrl: API_BASE_URL, token }).catch(() => undefined);
  }, [native, permissions.running, token]);

  // Mirror the trader's saved preferences into native storage so background
  // scans use the same threshold, duration/timeframe and custom strategy.
  useEffect(() => {
    if (!native) return;
    TradingOverlay.setTradeSettings({
      binaryMinConfidence: tradeSettings.binary_min_confidence,
      binaryDurationSeconds: tradeSettings.binary_duration_seconds,
      binaryStrategy: tradeSettings.binary_strategy,
      forexMinConfidence: tradeSettings.forex_min_confidence,
      forexTimeframe: tradeSettings.forex_timeframe,
      forexStrategy: tradeSettings.forex_strategy,
    }).catch(() => undefined);
  }, [native, tradeSettings]);

  async function stopWidget() {
    await TradingOverlay.stopOverlay();
    setPermissions((current) => ({ ...current, running: false }));
    setNotice(null);
  }

  /** Starts the widget in the requested mode (or switches mode if running). */
  async function handleMode(nextMode: SignalMode) {
    if (busy) return;
    setError(null);
    setMode(nextMode);

    if (!native) {
      setNotice('Start the widget from the installed Android app — the browser preview cannot draw over other apps.');
      return;
    }

    if (permissions.running) {
      try {
        await TradingOverlay.setMode({ mode: nextMode });
        setNotice(`${nextMode === 'BINARY' ? 'Binary' : 'Forex'} mode — tap the widget for one live signal.`);
      } catch (err) {
        setError(err instanceof Error ? err.message : 'Could not switch mode.');
      }
      return;
    }

    await startWidget(nextMode);
  }

  async function startWidget(nextMode: SignalMode) {
    setBusy(true);
    try {
      if (!token) {
        setError('Sign in again before starting the widget.');
        return;
      }
      if (!isConfiguredServerUrl()) {
        setError('This build is missing its backend URL. Reinstall the official app.');
        return;
      }

      if (!permissions.notifications) {
        try {
          await TradingOverlay.requestNotificationPermission();
        } catch {
          // Below Android 13 there is no notification permission.
        }
      }

      if (!permissions.overlay) {
        await TradingOverlay.requestOverlayPermission();
        setNotice('Allow “Display over other apps”, then tap the mode button again.');
        await refreshPermissions();
        return;
      }

      setNotice('Approve screen capture in the Android dialog to start the widget.');
      const result = await TradingOverlay.startOverlay({
        serverUrl: API_BASE_URL,
        token,
        mode: nextMode,
      });
      if (result.started) {
        setPermissions((current) => ({ ...current, running: true }));
        setNotice(null);
        await TradingOverlay.setVoiceEnabled({ enabled: voiceAlerts }).catch(() => undefined);
      } else {
        setNotice(null);
        setError('Screen capture was not approved, so the widget did not start.');
      }
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Could not start the widget.');
      await refreshPermissions();
    } finally {
      setBusy(false);
    }
  }

  async function handleToggle() {
    if (busy) return;
    setError(null);
    if (!native) {
      setNotice('Start the widget from the installed Android app — the browser preview cannot draw over other apps.');
      return;
    }
    if (permissions.running) {
      setBusy(true);
      try {
        await stopWidget();
      } catch (err) {
        setError(err instanceof Error ? err.message : 'Could not stop the widget.');
      } finally {
        setBusy(false);
      }
      return;
    }
    await startWidget(mode);
  }

  const displayName = user?.full_name || user?.username || 'Trader';
  const planName = user?.active_plan_name || 'Active plan';

  const orbitStyle = (angle: number): CSSProperties => ({ '--angle': `${angle}deg` }) as CSSProperties;

  return (
    <div className="app">
      <header className="app-header">
        {appIcon ? (
          <img className="avatar avatar-image" src={appIcon} alt={`${appName} icon`} />
        ) : (
          <div className="avatar">{initials(appName)}</div>
        )}
        <div className="header-text">
          <h1>{appName}</h1>
          <p className="plan-line">
            <span className="pill pill-ok">{planName}</span>
            <span className={`pill ${permissions.running ? 'pill-live' : ''}`}>
              {permissions.running ? `${mode === 'BINARY' ? 'BIN' : 'FX'} live` : 'Idle'}
            </span>
          </p>
        </div>
        <button type="button" className="icon-btn" onClick={onOpenSettings} aria-label="Settings">
          <svg viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" strokeWidth="1.8">
            <circle cx="12" cy="12" r="3.2" />
            <path d="M19.4 15a1.7 1.7 0 0 0 .34 1.87l.06.06a2 2 0 1 1-2.83 2.83l-.06-.06a1.7 1.7 0 0 0-1.87-.34 1.7 1.7 0 0 0-1 1.56V21a2 2 0 1 1-4 0v-.11a1.7 1.7 0 0 0-1.11-1.56 1.7 1.7 0 0 0-1.87.34l-.06.06a2 2 0 1 1-2.83-2.83l.06-.06A1.7 1.7 0 0 0 4.6 15a1.7 1.7 0 0 0-1.56-1H3a2 2 0 1 1 0-4h.11A1.7 1.7 0 0 0 4.6 8.9a1.7 1.7 0 0 0-.34-1.87l-.06-.06a2 2 0 1 1 2.83-2.83l.06.06A1.7 1.7 0 0 0 9 4.6a1.7 1.7 0 0 0 1-1.56V3a2 2 0 1 1 4 0v.11a1.7 1.7 0 0 0 1 1.56 1.7 1.7 0 0 0 1.87-.34l.06-.06a2 2 0 1 1 2.83 2.83l-.06.06A1.7 1.7 0 0 0 19.4 9v.11a1.7 1.7 0 0 0 1.56 1H21a2 2 0 1 1 0 4h-.11a1.7 1.7 0 0 0-1.49 1Z" />
          </svg>
        </button>
      </header>

      <p className="hub-user">
        Signed in as <strong>{displayName}</strong>
      </p>

      {notice ? <div className="alert info">{notice}</div> : null}
      {error ? (
        <div className="alert error" role="alert">
          {error}
        </div>
      ) : null}

      <section className="hub" aria-label="Control hub">
        <div className={`hub-ring${permissions.running ? ' live' : ''}`} aria-hidden="true" />

        <button
          type="button"
          className={`hub-center${permissions.running ? ' on' : ''}`}
          onClick={() => void handleToggle()}
          disabled={busy}
          aria-pressed={permissions.running}
          aria-label={permissions.running ? 'Stop the trading widget' : 'Start the trading widget'}
        >
          <span className="hub-center-icon" aria-hidden="true">
            {permissions.running ? (
              <svg viewBox="0 0 24 24" width="26" height="26" fill="currentColor">
                <rect x="6.5" y="6.5" width="11" height="11" rx="2.5" />
              </svg>
            ) : (
              <svg viewBox="0 0 24 24" width="26" height="26" fill="currentColor">
                <path d="M8 5.5v13a1 1 0 0 0 1.53.85l10-6.5a1 1 0 0 0 0-1.7l-10-6.5A1 1 0 0 0 8 5.5Z" />
              </svg>
            )}
          </span>
          <strong>{busy ? 'Please wait…' : permissions.running ? 'Stop' : 'Start'}</strong>
          <small>{permissions.running ? 'Widget is live' : 'Trading widget'}</small>
        </button>

        <button
          type="button"
          className={`hub-orbit${mode === 'BINARY' ? ' active' : ''}`}
          style={orbitStyle(-90)}
          onClick={() => void handleMode('BINARY')}
          aria-label="Binary signal mode"
        >
          <span aria-hidden="true">BIN</span>
          <small>Binary Signal</small>
        </button>

        <button
          type="button"
          className={`hub-orbit${mode === 'FOREX' ? ' active' : ''}`}
          style={orbitStyle(30)}
          onClick={() => void handleMode('FOREX')}
          aria-label="Forex signal mode"
        >
          <span aria-hidden="true">FX</span>
          <small>Forex Signal</small>
        </button>

        <button
          type="button"
          className="hub-orbit"
          style={orbitStyle(150)}
          onClick={onOpenSettings}
        >
          <span aria-hidden="true">⚙</span>
          <small>Settings</small>
        </button>
      </section>

      <p className="hub-caption">
        {permissions.running
          ? 'Analysis runs in the background; tap the widget once for one live signal. It never repeats on its own.'
          : 'Choose Binary or Forex, approve screen capture, then tap the widget for a signal.'}
      </p>

      <p className="footer-note">
        Signals are technical analysis only and are not financial advice. Trade at your own risk.
      </p>
    </div>
  );
}
