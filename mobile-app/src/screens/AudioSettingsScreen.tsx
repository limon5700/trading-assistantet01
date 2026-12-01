import { useEffect, useState } from 'react';
import { useSession } from '../lib/session';
import { TradingOverlay, isNativeOverlayAvailable } from '../lib/overlay';
import { VOICE_LANGUAGES, voiceOption, type VoiceLanguage } from '../lib/voice';

interface AudioSettingsScreenProps {
  onBack: () => void;
}

/** Output audio language, opened from Settings → Audio settings. */
export function AudioSettingsScreen({ onBack }: AudioSettingsScreenProps) {
  const { voiceLanguage, setVoiceLanguage } = useSession();

  const [busy, setBusy] = useState<string | null>(null);
  const [flash, setFlash] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    if (!flash) return undefined;
    const timer = window.setTimeout(() => setFlash(null), 2400);
    return () => window.clearTimeout(timer);
  }, [flash]);

  const current = voiceOption(voiceLanguage);

  async function choose(code: VoiceLanguage) {
    if (busy) return;
    const option = voiceOption(code);
    setBusy(code);
    setError(null);
    setVoiceLanguage(code);

    try {
      if (isNativeOverlayAvailable()) {
        await TradingOverlay.setVoiceLanguage({ language: code });
        await TradingOverlay.testVoice({ text: option.sample });
        setFlash(`Voice output is now ${option.label}.`);
      } else if (typeof window !== 'undefined' && 'speechSynthesis' in window) {
        const utterance = new SpeechSynthesisUtterance(option.sample);
        utterance.lang = option.locale;
        window.speechSynthesis.cancel();
        window.speechSynthesis.speak(utterance);
        setFlash(`Voice output is now ${option.label}.`);
      } else {
        setFlash(`${option.label} saved. This build has no text-to-speech engine.`);
      }
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Could not change the voice language.');
    } finally {
      setBusy(null);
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
          <h1>Audio settings</h1>
          <p>Output voice language · {current.label}</p>
        </div>
      </header>

      {flash ? <div className="alert info">{flash}</div> : null}
      {error ? (
        <div className="alert error" role="alert">
          {error}
        </div>
      ) : null}

      <section className="card">
        <h2>Output audio language</h2>
        <p className="hint">Every sentence the widget speaks uses this language.</p>

        <div className="menu-list">
          {VOICE_LANGUAGES.map((option) => {
            const active = option.code === voiceLanguage;
            return (
              <button
                key={option.code}
                type="button"
                className="menu-item"
                onClick={() => void choose(option.code)}
                disabled={busy !== null}
                aria-pressed={active}
              >
                <span>
                  <span className="menu-label">{option.label}</span>
                  <small>{option.native}</small>
                </span>
                <span className={active ? 'menu-chevron active' : 'menu-chevron'} aria-hidden="true">
                  {active ? '✓' : '›'}
                </span>
              </button>
            );
          })}
        </div>

        <button
          type="button"
          className="btn btn-block"
          onClick={() => void choose(voiceLanguage)}
          disabled={busy !== null}
        >
          {busy ? 'Speaking…' : 'Play sample'}
        </button>
      </section>

      <p className="footer-note">
        The spoken language is independent of the signal text, which stays in English.
      </p>
    </div>
  );
}
