import { useMemo, useState } from 'react';
import { useSession } from '../lib/session';
import { UpgradePlans } from '../components/UpgradePlans';

interface AccountScreenProps {
  onBack: () => void;
}

function formatDate(value: string | null): string {
  if (!value) return '—';
  const iso = value.includes('T') ? value : `${value.replace(' ', 'T')}Z`;
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return value;
  return date.toLocaleDateString(undefined, { year: 'numeric', month: 'short', day: 'numeric' });
}

function addDays(value: string | null, days: number): string | null {
  if (!value) return null;
  const iso = value.includes('T') ? value : `${value.replace(' ', 'T')}Z`;
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return null;
  if (days >= 36500) return null;
  date.setDate(date.getDate() + days);
  return date.toLocaleDateString(undefined, { year: 'numeric', month: 'short', day: 'numeric' });
}

/** Profile details and plan renewal, opened from Settings → Manage account. */
export function AccountScreen({ onBack }: AccountScreenProps) {
  const { user, plans } = useSession();
  const [upgrading, setUpgrading] = useState(false);

  const activePlan = useMemo(
    () => plans.find((plan) => plan.id === user?.active_plan_id) ?? null,
    [plans, user?.active_plan_id],
  );
  const expiry = activePlan ? addDays(user?.created_at ?? null, activePlan.duration_days) : null;

  if (upgrading) {
    return <UpgradePlans onBack={() => setUpgrading(false)} />;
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
          <h1>Manage account</h1>
          <p>Profile, plan and activation</p>
        </div>
      </header>

      <section className="card">
        <div className="card-head">
          <h2>Profile &amp; current plan</h2>
          <span className={`pill ${user?.account_status === 'ACTIVE' ? 'pill-ok' : 'pill-warn'}`}>
            {user?.account_status ?? '—'}
          </span>
        </div>
        <dl className="detail-list">
          <div>
            <dt>Full name</dt>
            <dd>{user?.full_name ?? '—'}</dd>
          </div>
          <div>
            <dt>Username</dt>
            <dd>@{user?.username ?? '—'}</dd>
          </div>
          <div>
            <dt>Email</dt>
            <dd>{user?.email ?? '—'}</dd>
          </div>
          <div>
            <dt>Phone</dt>
            <dd>{user?.phone || '—'}</dd>
          </div>
          <div>
            <dt>Plan</dt>
            <dd>
              <span className="pill pill-ok">{user?.active_plan_name || 'No plan yet'}</span>
            </dd>
          </div>
          <div>
            <dt>Expiry</dt>
            <dd>{expiry ? `Active until ${expiry}` : activePlan?.duration_days === 36500 ? 'Lifetime' : '—'}</dd>
          </div>
          <div>
            <dt>Activation code</dt>
            <dd className="mono">{user?.activation_code_used || '—'}</dd>
          </div>
          <div>
            <dt>Member since</dt>
            <dd>{formatDate(user?.created_at ?? null)}</dd>
          </div>
        </dl>
        <button type="button" className="btn btn-primary btn-block" onClick={() => setUpgrading(true)}>
          Upgrade Plan
        </button>
      </section>

      <p className="footer-note">Crypto payments are verified on-chain and cannot be reversed.</p>
    </div>
  );
}
