import { useEffect, useState } from 'react';
import { useSession } from '../lib/session';
import { TradingOverlay, isNativeOverlayAvailable } from '../lib/overlay';

interface ForexSettingsScreenProps {
  onBack: () => void;
}

const TIMEFRAMES = ['1M', '5M', '15M', '1H', '4H'];

/** Forex-only trade rules, opened from Settings → Forex trade settings. */
export function ForexSettingsScreen({ onBack }: ForexSettingsScreenProps) {
  const { tradeSettings, saveTradeSettings } = useSession();

  const [confidence, setConfidence] = useState(tradeSettings.forex_min_confidence);
  const [timeframe, setTimeframe] = useState(tradeSettings.forex_timeframe);
  const [strategy, setStrategy] = useState(tradeSettings.forex_strategy);
  const [saving, setSaving] = useState(false);
  const [savedFlash, setSavedFlash] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    setConfidence(tradeSettings.forex_min_confidence);
    setTimeframe(tradeSettings.forex_timeframe);
    setStrategy(tradeSettings.forex_strategy);
  }, [tradeSettings]);

  useEffect(() => {
    if (!savedFlash) return undefined;
    const timer = window.setTimeout(() => setSavedFlash(null), 2400);
    return () => window.clearTimeout(timer);
  }, [savedFlash]);

  const dirty =
    confidence !== tradeSettings.forex_min_confidence ||
    timeframe !== tradeSettings.forex_timeframe ||
    strategy !== tradeSettings.forex_strategy;

  async function save() {
    if (saving) return;
    setSaving(true);
    setError(null);
    try {
      await saveTradeSettings({
        forex_min_confidence: confidence,
        forex_timeframe: timeframe,
        forex_strategy: strategy,
      });
      // Push the new values straight into the floating widget as well.
      if (isNativeOverlayAvailable()) {
        await TradingOverlay.setTradeSettings({
          binaryMinConfidence: tradeSettings.binary_min_confidence,
          binaryDurationSeconds: tradeSettings.binary_duration_seconds,
          binaryStrategy: tradeSettings.binary_strategy,
          forexMinConfidence: confidence,
          forexTimeframe: timeframe,
          forexStrategy: strategy,
        }).catch(() => undefined);
      }
      setSavedFlash('Forex settings saved. The AI now uses them on every scan.');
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
          <div className="range-head">
            <label htmlFor="forex-confidence">Minimum confidence</label>
            <strong>{confidence}%</strong>
          </div>
          <input
            id="forex-confidence"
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
        </div>

        <div className="field">
          <label className="field-label" htmlFor="forex-strategy">
            My forex strategy
          </label>
          <textarea
            id="forex-strategy"
            className="input textarea"
            rows={4}
            maxLength={4000}
            placeholder="e.g. Only take SMC continuation after a liquidity sweep. Minimum 1:2 risk-to-reward. Avoid news candles."
            value={strategy}
            onChange={(event) => setStrategy(event.target.value)}
          />
          <p className="micro-hint">Your notes are sent to the AI with every forex scan.</p>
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
