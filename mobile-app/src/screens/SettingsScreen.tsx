import { useEffect, useState } from 'react';
import { useSession } from '../lib/session';
import { TradingOverlay, isNativeOverlayAvailable } from '../lib/overlay';
import { APP_VERSION } from '../lib/settings';
import { voiceOption } from '../lib/voice';
import { LegalModal } from '../components/LegalModal';

interface SettingsScreenProps {
  onBack: () => void;
  onOpenAccount: () => void;
  onOpenBinary: () => void;
  onOpenForex: () => void;
  onOpenAudio: () => void;
}

export function SettingsScreen({
  onBack,
  onOpenAccount,
  onOpenBinary,
  onOpenForex,
  onOpenAudio,
}: SettingsScreenProps) {
  const { settings, config, voiceAlerts, setVoiceAlerts, voiceLanguage, logout } = useSession();

  const [savedFlash, setSavedFlash] = useState<string | null>(null);
  const [voiceBusy, setVoiceBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [legal, setLegal] = useState<'terms' | 'about' | null>(null);

  useEffect(() => {
    if (!savedFlash) return undefined;
    const timer = window.setTimeout(() => setSavedFlash(null), 2400);
    return () => window.clearTimeout(timer);
  }, [savedFlash]);

  function openSupport() {
    if (!settings.support_contact_link) {
      setError('Support contact is not published yet.');
      return;
    }
    window.open(settings.support_contact_link, '_blank', 'noopener,noreferrer');
  }

  async function testVoice() {
    if (voiceBusy) return;
    setVoiceBusy(true);
    setError(null);
    const option = voiceOption(voiceLanguage);
    try {
      if (isNativeOverlayAvailable()) {
        await TradingOverlay.testVoice({ text: option.sample });
        setSavedFlash(`Test sentence sent to Android text-to-speech in ${option.label}.`);
      } else if (typeof window !== 'undefined' && 'speechSynthesis' in window) {
        const utterance = new SpeechSynthesisUtterance(option.sample);
        utterance.lang = option.locale;
        window.speechSynthesis.cancel();
        window.speechSynthesis.speak(utterance);
        setSavedFlash(`Test sentence sent to the browser voice engine in ${option.label}.`);
      } else {
        setError('This device has no text-to-speech engine available.');
      }
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Could not test the voice output.');
    } finally {
      setVoiceBusy(false);
    }
  }

  return (
    <div className="app">
      <header className="app-header">
        <button type="button" className="icon-btn" onClick={onBack} aria-label="Back">
          <svg viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" strokeWidth="2">
            <path d="M15 5l-7 7 7 7" strokeLinecap="round" strokeLinejoin="round" />
          </svg>
        </button>
        <div className="header-text">
          <h1>Settings</h1>
          <p>Account, trade rules and voice</p>
        </div>
      </header>

      {savedFlash ? <div className="alert info">{savedFlash}</div> : null}
      {error ? (
        <div className="alert error" role="alert">
          {error}
        </div>
      ) : null}

      <section className="card">
        <h2>Account</h2>
        <div className="menu-list">
          <button type="button" className="menu-item" onClick={onOpenAccount}>
            <span>
              <span className="menu-label">Manage account</span>
              <small>Profile data, activation and plan upgrade</small>
            </span>
            <span className="menu-chevron" aria-hidden="true">
              ›
            </span>
          </button>
        </div>
      </section>

      <section className="card">
        <h2>Trade settings</h2>
        <div className="menu-list">
          <button type="button" className="menu-item" onClick={onOpenBinary}>
            <span>
              <span className="menu-label">Binary trade settings</span>
              <small>Preferred trade duration</small>
            </span>
            <span className="menu-chevron" aria-hidden="true">
              ›
            </span>
          </button>
          <button type="button" className="menu-item" onClick={onOpenForex}>
            <span>
              <span className="menu-label">Forex trade settings</span>
              <small>Preferred timeframe</small>
            </span>
            <span className="menu-chevron" aria-hidden="true">
              ›
            </span>
          </button>
        </div>
      </section>

      <section className="card">
        <h2>Voice &amp; app info</h2>
        <div className="menu-list">
          <button type="button" className="menu-item" onClick={onOpenAudio}>
            <span>
              <span className="menu-label">Audio settings</span>
              <small>Output voice language · {voiceOption(voiceLanguage).label}</small>
            </span>
            <span className="menu-chevron" aria-hidden="true">
              ›
            </span>
          </button>
        </div>

        <div className="setting-row">
          <div>
            <p className="setting-title">Voice alerts</p>
            <p className="micro-hint">Speak every delivered signal with Android text-to-speech.</p>
          </div>
          <button
            type="button"
            role="switch"
            aria-checked={voiceAlerts}
            className={`switch${voiceAlerts ? ' on' : ''}`}
            onClick={() => {
              setVoiceAlerts(!voiceAlerts);
              if (isNativeOverlayAvailable()) {
                void TradingOverlay.setVoiceEnabled({ enabled: !voiceAlerts }).catch(() => undefined);
              }
            }}
            aria-label="Toggle voice alerts"
          >
            <span />
          </button>
        </div>

        <button type="button" className="btn btn-block" onClick={() => void testVoice()} disabled={voiceBusy}>
          {voiceBusy ? 'Speaking…' : 'Test Voice'}
        </button>

        <div className="info-links">
          <button type="button" className="link-btn" onClick={() => setLegal('terms')}>
            Terms &amp; Conditions
          </button>
          <button type="button" className="link-btn" onClick={() => setLegal('about')}>
            About Us
          </button>
          <button type="button" className="link-btn" onClick={openSupport}>
            Contact Support
          </button>
        </div>

        <p className="micro-hint">
          Liven · v{APP_VERSION}
        </p>
      </section>

      <section className="card">
        <h2>Session</h2>
        <p className="hint">
          {isNativeOverlayAvailable()
            ? 'Signing out stops the widget on this device.'
            : 'You are viewing the browser preview of the app.'}
        </p>
        <button type="button" className="btn btn-danger-outline btn-block" onClick={logout}>
          Sign out
        </button>
      </section>

      <p className="footer-note">
        Signals are technical analysis only and are not financial advice. Trade at your own risk.
      </p>

      <LegalModal
        open={legal !== null}
        title={
          legal === 'terms'
            ? config?.terms_title || 'Terms & Conditions'
            : config?.about_title || 'About Us'
        }
        content={legal === 'terms' ? config?.terms_and_conditions || '' : config?.about_us || ''}
        onClose={() => setLegal(null)}
      />
    </div>
  );
}
