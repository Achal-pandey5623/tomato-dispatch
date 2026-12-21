export interface GeoPoint {
  lat: number;
  lng: number;
}

export interface OrderResponse {
  id: string;
  customer_id: string;
  restaurant_id: string;
  assigned_rider_id?: string | null;
  status: 'PLACED' | 'ACCEPTED' | 'READY' | 'PICKED_UP' | 'DELIVERED' | 'CANCELLED';
  payment_status: string;
  total: number;
  currency?: string;
  pickup: GeoPoint;
  dropoff: GeoPoint;
  rider_location?: { lat: number; lng: number; updated_at: string } | null;
  eta_seconds?: number | null;
  delay_reason?: string | null;
  placed_at: string;
}

export interface EvalActors {
  riders: Array<{ id: string; token: string; capacity: number }>;
  restaurants: Array<{ id: string; token: string }>;
  customers: Array<{ id: string; token: string }>;
}

export interface OfferItem {
  offer_id: string;
  order_id: string;
  status?: string;
  distance_km?: number;
  batch_order?: boolean;
  expires_at?: string;
}

export interface SupportResponse {
  order_id: string;
  status: string;
  delay_reason: string;
  answer: string;
  mode: string;
  tool_calls: Array<{
    tool: string;
    arguments: Record<string, unknown>;
    result: Record<string, unknown>;
  }>;
}

export async function apiFetch<T>(
  path: string,
  options: RequestInit & { token?: string } = {}
): Promise<T> {
  const { token, headers, ...rest } = options;
  const res = await fetch(path, {
    ...rest,
    headers: {
      'Content-Type': 'application/json',
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
      ...(headers || {}),
    },
  });
  const data = await res.json().catch(() => ({}));
  if (!res.ok) {
    const msg = data?.error?.message || `HTTP ${res.status}`;
    throw new Error(msg);
  }
  return data as T;
}

export async function signWebhookHmac(secret: string, rawBody: string): Promise<string> {
  const ts = Math.floor(Date.now() / 1000).toString();
  const encoder = new TextEncoder();
  const key = await crypto.subtle.importKey(
    'raw',
    encoder.encode(secret),
    { name: 'HMAC', hash: 'SHA-256' },
    false,
    ['sign']
  );
  const sigBuf = await crypto.subtle.sign('HMAC', key, encoder.encode(`${ts}.${rawBody}`));
  const hex = Array.from(new Uint8Array(sigBuf))
    .map((b) => b.toString(16).padStart(2, '0'))
    .join('');
  return `t=${ts},v1=${hex}`;
}

export function formatEta(seconds?: number | null): string {
  if (seconds == null) return '—';
  if (seconds <= 0) return 'Arrived';
  const m = Math.floor(seconds / 60);
  const s = seconds % 60;
  return m > 0 ? `${m}m ${s}s` : `${s}s`;
}
