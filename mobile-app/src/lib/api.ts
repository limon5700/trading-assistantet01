import { API_BASE_URL } from './settings';

export type AccountStatus = 'PENDING' | 'ACTIVE' | 'SUSPENDED';

export interface AuthUser {
  id: number;
  full_name: string;
  username: string;
  email: string;
  phone: string | null;
  account_status: AccountStatus;
  active_plan_id: number | null;
  active_plan_name: string | null;
  activation_code_used: string | null;
  last_active_at: string | null;
  created_at: string;
}

export interface Plan {
  id: number;
  name: string;
  plan_type: 'FREE' | 'PAID';
  price: number;
  duration_days: number;
  description: string;
  features: string[];
  is_active: boolean;
  created_at: string;
}

export interface AppSettings {
  affiliate_link: string;
  support_contact_link: string;
  app_name?: string;
  app_icon_url?: string;
  terms_and_conditions?: string;
  about_us?: string;
  default_plan_type?: string;
  crypto_network?: 'BEP20' | 'TRC20';
  crypto_wallet_address?: string;
}

export interface PublicConfig {
  app_name: string;
  app_icon_url: string;
  terms_and_conditions: string;
  terms_title: string;
  about_us: string;
  about_title: string;
  affiliate_link: string;
  support_contact_link: string;
  plans: Plan[];
}

export type SignalMode = 'BINARY' | 'FOREX';

export type CandleEntry = 'RUNNING_CANDLE' | 'NEXT_CANDLE';

interface AnalysisBase {
  /** The server never returns a non-directional answer. */
  signal: 'BUY' | 'SELL';
  confidence: number;
  asset: string;
  candle_entry: CandleEntry;
  reason: string;
  voice_summary: string;
}

export interface BinaryAnalysis extends AnalysisBase {
  mode: 'BINARY';
  duration_seconds: number;
  expiry_label: string;
  entry_time: string;
}

export interface ForexAnalysis extends AnalysisBase {
  mode: 'FOREX';
  timeframe: string;
  entry_price: string;
  stop_loss: string;
  take_profit: string;
  duration_seconds: number;
  expiry_label: string;
}

export type ChartAnalysis = BinaryAnalysis | ForexAnalysis;

export interface TradeSettings {
  binary_min_confidence: number;
  binary_duration_seconds: number;
  binary_strategy: string;
  forex_min_confidence: number;
  forex_timeframe: string;
  forex_expiry_seconds: number;
  forex_strategy: string;
}

export type PaymentStatus = 'PENDING' | 'VERIFIED' | 'FAILED';

export interface CryptoPayment {
  id: number;
  user_id: number;
  plan_id: number;
  plan_name: string | null;
  expected_amount_usdt: number;
  network: 'BEP20' | 'TRC20';
  wallet_address: string;
  tx_hash: string | null;
  status: PaymentStatus;
  verified_at: string | null;
  created_at: string;
}

export interface PaymentIntentResponse {
  payment: CryptoPayment;
  plan: Plan;
}

export interface PaymentVerificationResponse extends SessionPayload {
  verified: boolean;
  payment: CryptoPayment;
}

export interface SessionPayload {
  user: AuthUser;
  settings: AppSettings;
  plans: Plan[];
}

export interface AuthResponse extends SessionPayload {
  token: string;
}

export interface SignupInput {
  full_name: string;
  username: string;
  email: string;
  phone: string;
  password: string;
  confirm_password: string;
}

export class ApiError extends Error {
  status: number;
  code?: string;

  constructor(message: string, status: number, code?: string) {
    super(message);
    this.name = 'ApiError';
    this.status = status;
    this.code = code;
  }
}

interface RequestOptions {
  method?: 'GET' | 'POST' | 'PUT' | 'DELETE';
  body?: unknown;
  token?: string | null;
}

async function request<T>(path: string, options: RequestOptions = {}): Promise<T> {
  const base = API_BASE_URL;
  const headers: Record<string, string> = { Accept: 'application/json' };
  if (options.body !== undefined) headers['Content-Type'] = 'application/json';
  if (options.token) headers.Authorization = `Bearer ${options.token}`;

  let response: Response;
  try {
    response = await fetch(`${base}${path}`, {
      method: options.method ?? 'GET',
      headers,
      body: options.body === undefined ? undefined : JSON.stringify(options.body),
    });
  } catch {
    throw new ApiError('Cannot reach the server. Check your internet connection.', 0);
  }

  const text = await response.text();
  let data: unknown = null;
  if (text) {
    try {
      data = JSON.parse(text);
    } catch {
      data = null;
    }
  }

  if (!response.ok) {
    const payload = (data ?? {}) as { error?: string; code?: string };
    throw new ApiError(
      payload.error || `Request failed (${response.status})`,
      response.status,
      payload.code,
    );
  }

  return data as T;
}

export const userApi = {
  signup(input: SignupInput): Promise<AuthResponse> {
    return request<AuthResponse>('/api/auth/signup', { method: 'POST', body: input });
  },

  login(identifier: string, password: string): Promise<AuthResponse> {
    return request<AuthResponse>('/api/auth/login', {
      method: 'POST',
      body: { identifier, password },
    });
  },

  me(token: string): Promise<SessionPayload> {
    return request<SessionPayload>('/api/auth/me', { token });
  },

  activate(token: string, activationCode: string): Promise<SessionPayload> {
    return request<SessionPayload>('/api/auth/activate', {
      method: 'POST',
      token,
      body: { activation_code: activationCode },
    });
  },
};

export const publicApi = {
  config(): Promise<PublicConfig> {
    return request<PublicConfig>('/api/public/config');
  },
};

export const tradeSettingsApi = {
  get(token: string): Promise<{ settings: TradeSettings }> {
    return request<{ settings: TradeSettings }>('/api/user/trade-settings', { token });
  },

  save(token: string, patch: Partial<TradeSettings>): Promise<{ settings: TradeSettings }> {
    return request<{ settings: TradeSettings }>('/api/user/trade-settings', {
      method: 'PUT',
      token,
      body: patch,
    });
  },
};

export const paymentApi = {
  start(token: string, planId: number): Promise<PaymentIntentResponse> {
    return request<PaymentIntentResponse>('/api/payments/start', {
      method: 'POST',
      token,
      body: { plan_id: planId },
    });
  },

  get(token: string, paymentId: number): Promise<{ payment: CryptoPayment }> {
    return request<{ payment: CryptoPayment }>(`/api/payments/${paymentId}`, { token });
  },

  verify(token: string, paymentId: number, txHash: string): Promise<PaymentVerificationResponse> {
    return request<PaymentVerificationResponse>('/api/payments/verify-crypto', {
      method: 'POST',
      token,
      body: { payment_id: paymentId, tx_hash: txHash.trim() },
    });
  },
};
