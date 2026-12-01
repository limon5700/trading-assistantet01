import { useEffect, useState } from 'react';
import { useSession } from '../lib/session';
import { TradingOverlay, isNativeOverlayAvailable } from '../lib/overlay';

interface BinarySettingsScreenProps {
  onBack: () => void;
}

const DURATIONS = [5, 15, 30, 60, 180, 300];

function durationLabel(seconds: number): string {
  if (seconds < 60) return `${seconds}s`;
  return `${seconds / 60}m`;
}

/** Binary-only trade rules, opened from Settings → Binary trade settings. */
export function BinarySettingsScreen({ onBack }: BinarySettingsScreenProps) {
  const { tradeSettings, saveTradeSettings } = useSession();

  const [duration, setDuration] = useState(tradeSettings.binary_duration_seconds);
  const [saving, setSaving] = useState(false);
  const [savedFlash, setSavedFlash] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    setDuration(tradeSettings.binary_duration_seconds);
  }, [tradeSettings]);

  useEffect(() => {
    if (!savedFlash) return undefined;
    const timer = window.setTimeout(() => setSavedFlash(null), 2400);
    return () => window.clearTimeout(timer);
  }, [savedFlash]);

  const dirty = duration !== tradeSettings.binary_duration_seconds;

  async function save() {
    if (saving) return;
    setSaving(true);
    setError(null);
    try {
      await saveTradeSettings({ binary_duration_seconds: duration });
      // Push the new values straight into the floating widget as well.
      if (isNativeOverlayAvailable()) {
        await TradingOverlay.setTradeSettings({
          binaryMinConfidence: tradeSettings.binary_min_confidence,
          binaryDurationSeconds: duration,
          binaryStrategy: tradeSettings.binary_strategy,
          forexMinConfidence: tradeSettings.forex_min_confidence,
          forexTimeframe: tradeSettings.forex_timeframe,
          forexExpirySeconds: tradeSettings.forex_expiry_seconds,
          forexStrategy: tradeSettings.forex_strategy,
        }).catch(() => undefined);
      }
      setSavedFlash('Binary duration saved. The AI now uses it on every scan.');
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Could not save your binary settings.');
    } finally {
      setSaving(false);
    }
  }

  return (
    <div className="app">
      <header className="app-header">
        <button type="button" className="icon-btn" onClick={onBack} aria-label="Back to settings">
          <svg viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" strokeWidth="2">
            <path d="M15 5l-7 7 7 7" strokeLinecap="round" strokeLinejoin="round" />
          </svg>
        </button>
        <div className="header-text">
          <h1>Binary settings</h1>
          <p>Used for every BINARY scan</p>
        </div>
      </header>

      {savedFlash ? <div className="alert info">{savedFlash}</div> : null}
      {error ? (
        <div className="alert error" role="alert">
          {error}
        </div>
      ) : null}

      <section className="card">
        <div className="range-field">
          <span className="range-head">
            <span>Expiry time</span>
            <strong>{durationLabel(duration)}</strong>
          </span>
          <div className="chip-row">
            {DURATIONS.map((seconds) => (
              <button
                key={seconds}
                type="button"
                className={`chip${duration === seconds ? ' active' : ''}`}
                onClick={() => setDuration(seconds)}
              >
                {durationLabel(seconds)}
              </button>
            ))}
          </div>
          <p className="micro-hint">
            Signals are timed to this expiry and the widget holds its cooldown until it ends.
          </p>
        </div>

        <button
          type="button"
          className="btn btn-primary btn-block"
          onClick={() => void save()}
          disabled={saving || !dirty}
        >
          {saving ? 'Saving…' : dirty ? 'Save binary settings' : 'Saved'}
        </button>
      </section>

      <p className="footer-note">
        Signals are technical analysis only and are not financial advice. Trade at your own risk.
      </p>
    </div>
  );
}
