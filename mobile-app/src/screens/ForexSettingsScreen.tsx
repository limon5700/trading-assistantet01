import { useEffect, useState } from 'react';
import { useSession } from '../lib/session';
import { TradingOverlay, isNativeOverlayAvailable } from '../lib/overlay';

interface ForexSettingsScreenProps {
  onBack: () => void;
}

const TIMEFRAMES = ['1M', '5M', '15M', '1H', '4H'];

const EXPIRIES = [300, 900, 1800, 3600, 14400];

function expiryLabel(seconds: number): string {
  if (seconds < 3600) return `${seconds / 60}m`;
  return `${seconds / 3600}h`;
}

/** Forex-only trade rules, opened from Settings → Forex trade settings. */
export function ForexSettingsScreen({ onBack }: ForexSettingsScreenProps) {
  const { tradeSettings, saveTradeSettings } = useSession();

  const [timeframe, setTimeframe] = useState(tradeSettings.forex_timeframe);
  const [expiry, setExpiry] = useState(tradeSettings.forex_expiry_seconds);
  const [saving, setSaving] = useState(false);
  const [savedFlash, setSavedFlash] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    setTimeframe(tradeSettings.forex_timeframe);
    setExpiry(tradeSettings.forex_expiry_seconds);
  }, [tradeSettings]);

  useEffect(() => {
    if (!savedFlash) return undefined;
    const timer = window.setTimeout(() => setSavedFlash(null), 2400);
    return () => window.clearTimeout(timer);
  }, [savedFlash]);

  const dirty =
    timeframe !== tradeSettings.forex_timeframe ||
    expiry !== tradeSettings.forex_expiry_seconds;

  async function save() {
    if (saving) return;
    setSaving(true);
    setError(null);
    try {
      await saveTradeSettings({ forex_timeframe: timeframe, forex_expiry_seconds: expiry });
      // Push the new values straight into the floating widget as well.
      if (isNativeOverlayAvailable()) {
        await TradingOverlay.setTradeSettings({
          binaryMinConfidence: tradeSettings.binary_min_confidence,
          binaryDurationSeconds: tradeSettings.binary_duration_seconds,
          binaryStrategy: tradeSettings.binary_strategy,
          forexMinConfidence: tradeSettings.forex_min_confidence,
          forexTimeframe: timeframe,
          forexExpirySeconds: expiry,
          forexStrategy: tradeSettings.forex_strategy,
        }).catch(() => undefined);
      }
      setSavedFlash('Forex timeframe and expiry saved. The AI now uses them on every scan.');
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Could not save your forex settings.');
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
          <h1>Forex settings</h1>
          <p>Used for every FOREX scan</p>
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
            <span>Preferred timeframe</span>
            <strong>{timeframe}</strong>
          </span>
          <div className="chip-row">
            {TIMEFRAMES.map((value) => (
              <button
                key={value}
                type="button"
                className={`chip${timeframe === value ? ' active' : ''}`}
                onClick={() => setTimeframe(value)}
              >
                {value}
              </button>
            ))}
          </div>
          <p className="micro-hint">The AI reads the chart on this timeframe for every forex signal.</p>
        </div>

        <div className="range-field">
          <span className="range-head">
            <span>Expiry time</span>
            <strong>{expiryLabel(expiry)}</strong>
          </span>
          <div className="chip-row">
            {EXPIRIES.map((seconds) => (
              <button
                key={seconds}
                type="button"
                className={`chip${expiry === seconds ? ' active' : ''}`}
                onClick={() => setExpiry(seconds)}
              >
                {expiryLabel(seconds)}
              </button>
            ))}
          </div>
          <p className="micro-hint">
            Every forex signal expires on this clock and the widget holds its cooldown until it ends.
          </p>
        </div>

        <button
          type="button"
          className="btn btn-primary btn-block"
          onClick={() => void save()}
          disabled={saving || !dirty}
        >
          {saving ? 'Saving…' : dirty ? 'Save forex settings' : 'Saved'}
        </button>
      </section>

      <p className="footer-note">
        Signals are technical analysis only and are not financial advice. Trade at your own risk.
      </p>
    </div>
  );
}
