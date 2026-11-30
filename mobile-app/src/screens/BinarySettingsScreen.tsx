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

  const [confidence, setConfidence] = useState(tradeSettings.binary_min_confidence);
  const [duration, setDuration] = useState(tradeSettings.binary_duration_seconds);
  const [strategy, setStrategy] = useState(tradeSettings.binary_strategy);
  const [saving, setSaving] = useState(false);
  const [savedFlash, setSavedFlash] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    setConfidence(tradeSettings.binary_min_confidence);
    setDuration(tradeSettings.binary_duration_seconds);
    setStrategy(tradeSettings.binary_strategy);
  }, [tradeSettings]);

  useEffect(() => {
    if (!savedFlash) return undefined;
    const timer = window.setTimeout(() => setSavedFlash(null), 2400);
    return () => window.clearTimeout(timer);
  }, [savedFlash]);

  const dirty =
    confidence !== tradeSettings.binary_min_confidence ||
    duration !== tradeSettings.binary_duration_seconds ||
    strategy !== tradeSettings.binary_strategy;

  async function save() {
    if (saving) return;
    setSaving(true);
    setError(null);
    try {
      await saveTradeSettings({
        binary_min_confidence: confidence,
        binary_duration_seconds: duration,
        binary_strategy: strategy,
      });
      // Push the new values straight into the floating widget as well.
      if (isNativeOverlayAvailable()) {
        await TradingOverlay.setTradeSettings({
          binaryMinConfidence: confidence,
          binaryDurationSeconds: duration,
          binaryStrategy: strategy,
          forexMinConfidence: tradeSettings.forex_min_confidence,
          forexTimeframe: tradeSettings.forex_timeframe,
          forexStrategy: tradeSettings.forex_strategy,
        }).catch(() => undefined);
      }
      setSavedFlash('Binary settings saved. The AI now uses them on every scan.');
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
          <div className="range-head">
            <label htmlFor="binary-confidence">Minimum confidence</label>
            <strong>{confidence}%</strong>
          </div>
          <input
            id="binary-confidence"
            className="range"
            type="range"
            min={50}
            max={95}
            step={1}
            value={confidence}
            onChange={(event) => setConfidence(Number(event.target.value))}
          />
          <p className="micro-hint">Below this confidence the signal is still BUY/SELL, but with a lower confidence number.</p>
        </div>

        <div className="range-field">
          <span className="range-head">
            <span>Preferred duration</span>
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
        </div>

        <div className="field">
          <label className="field-label" htmlFor="binary-strategy">
            My binary strategy
          </label>
          <textarea
            id="binary-strategy"
            className="input textarea"
            rows={4}
            maxLength={4000}
            placeholder="e.g. Only trade the London/NY overlap. Skip signals against the 5M trend. Prefer bullish engulfing at support."
            value={strategy}
            onChange={(event) => setStrategy(event.target.value)}
          />
          <p className="micro-hint">Your notes are sent to the AI with every binary scan.</p>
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
