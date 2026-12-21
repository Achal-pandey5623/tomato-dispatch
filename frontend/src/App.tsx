import { useEffect, useMemo, useRef, useState } from 'react';
import {
  apiFetch,
  EvalActors,
  formatEta,
  OfferItem,
  OrderResponse,
  signWebhookHmac,
  SupportResponse,
} from './api';

type Tab = 'tracker' | 'demo' | 'ops' | 'support';
const STEPS: OrderResponse['status'][] = ['PLACED', 'ACCEPTED', 'READY', 'PICKED_UP', 'DELIVERED'];
const DEFAULT_WEBHOOK_SECRET = 'whsec_aiopen_r2_test';

function statusBadgeClass(status: string) {
  switch (status) {
    case 'DELIVERED':
    case 'SUCCEEDED':
      return 'badge badge-green';
    case 'READY':
    case 'PICKED_UP':
      return 'badge badge-accent';
    case 'ACCEPTED':
      return 'badge badge-blue';
    case 'CANCELLED':
    case 'RIDER_OFFLINE':
      return 'badge badge-red';
    default:
      return 'badge badge-amber';
  }
}

export default function App() {
  const [tab, setTab] = useState<Tab>('demo');
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);

  // Shared demo actors & order state
  const [actors, setActors] = useState<EvalActors | null>(null);
  const [order, setOrder] = useState<OrderResponse | null>(null);
  const [riderOffers, setRiderOffers] = useState<Array<{ riderId: string; riderToken: string; offer: OfferItem }>>([]);
  const [stepProgress, setStepProgress] = useState(0);

  // Live SSE tracker
  const [trackOrderId, setTrackOrderId] = useState('');
  const [trackToken, setTrackToken] = useState('');
  const [sseConnected, setSseConnected] = useState(false);
  const [sseEvents, setSseEvents] = useState<Array<{ time: string; type: string; summary: string }>>([]);
  const eventSourceRef = useRef<EventSource | null>(null);

  // AI Support
  const [supportOrderId, setSupportOrderId] = useState('');
  const [supportQuestion, setSupportQuestion] = useState('Where is my order and why is it late?');
  const [supportToken, setSupportToken] = useState('');
  const [supportResult, setSupportResult] = useState<SupportResponse | null>(null);

  // Ops dashboard
  const [adminToken, setAdminToken] = useState('');
  const [adminEmail, setAdminEmail] = useState('admin@tomato.local');
  const [adminPassword, setAdminPassword] = useState('admin123');
  const [opsOverview, setOpsOverview] = useState<Record<string, unknown> | null>(null);
  const [opsRiders, setOpsRiders] = useState<Array<Record<string, unknown>>>([]);
  const [opsOffers, setOpsOffers] = useState<Array<Record<string, unknown>>>([]);
  const [opsDelays, setOpsDelays] = useState<{ summary?: Record<string, number>; orders?: Array<Record<string, unknown>> } | null>(null);

  const flash = (msg: string) => {
    setError(null);
    setNotice(msg);
    setTimeout(() => setNotice((prev) => (prev === msg ? null : prev)), 4000);
  };

  const fail = (err: unknown) => {
    setNotice(null);
    setError(err instanceof Error ? err.message : String(err));
  };

  const connectSse = (oid: string, tok: string) => {
    if (eventSourceRef.current) {
      eventSourceRef.current.close();
    }
    if (!oid || !tok) return;
    const url = `/api/orders/${encodeURIComponent(oid)}/track?token=${encodeURIComponent(tok)}`;
    const es = new EventSource(url);
    eventSourceRef.current = es;

    const pushLog = (type: string, summary: string) => {
      setSseEvents((prev) => [{ time: new Date().toLocaleTimeString(), type, summary }, ...prev].slice(0, 40));
    };

    es.onopen = () => setSseConnected(true);
    es.onerror = () => setSseConnected(false);

    es.addEventListener('snapshot', (e: MessageEvent) => {
      const data = JSON.parse(e.data) as OrderResponse;
      setOrder(data);
      pushLog('snapshot', `Status ${data.status} | ETA ${formatEta(data.eta_seconds)}`);
    });
    es.addEventListener('status', (e: MessageEvent) => {
      const data = JSON.parse(e.data) as OrderResponse;
      setOrder(data);
      pushLog('status', `Order → ${data.status} | Rider ${data.assigned_rider_id ?? 'unassigned'}`);
    });
    es.addEventListener('payment', (e: MessageEvent) => {
      const data = JSON.parse(e.data) as OrderResponse;
      setOrder(data);
      pushLog('payment', `Payment → ${data.payment_status}`);
    });
    es.addEventListener('location', (e: MessageEvent) => {
      const loc = JSON.parse(e.data) as { lat: number; lng: number; eta_seconds: number; rider_id: string };
      setOrder((prev) =>
        prev
          ? {
              ...prev,
              rider_location: { lat: loc.lat, lng: loc.lng, updated_at: new Date().toISOString() },
              eta_seconds: loc.eta_seconds,
            }
          : prev
      );
      pushLog('location', `Rider (${loc.lat.toFixed(4)}, ${loc.lng.toFixed(4)}) | ETA ${formatEta(loc.eta_seconds)}`);
    });
  };

  useEffect(() => () => eventSourceRef.current?.close(), []);

  // Poll offers across ALL seeded riders while demo order is READY and unassigned
  useEffect(() => {
    if (!actors || !order || order.status !== 'READY' || order.assigned_rider_id) return;
    let cancelled = false;
    const poll = async () => {
      try {
        const results = await Promise.all(
          actors.riders.map(async (r) => {
            const res = await apiFetch<{ offers: OfferItem[] }>(`/api/riders/${r.id}/offers`, {
              token: r.token,
            });
            return (res.offers || [])
              .filter((o) => o.order_id === order.id)
              .map((offer) => ({ riderId: r.id, riderToken: r.token, offer }));
          })
        );
        if (!cancelled) {
          setRiderOffers(results.flat());
        }
      } catch {
        // ignore transient poll error
      }
    };
    poll();
    const timer = setInterval(poll, 750);
    return () => {
      cancelled = true;
      clearInterval(timer);
    };
  }, [actors, order]);

  const seedDemoActors = async () => {
    try {
      const res = await apiFetch<EvalActors>('/api/eval/actors', {
        method: 'POST',
        body: JSON.stringify({
          riders: 2,
          restaurants: 1,
          customers: 1,
          near: { lat: 12.9716, lng: 77.5946 },
          rider_capacity: 2,
        }),
      });
      setActors(res);
      setOrder(null);
      setRiderOffers([]);
      setStepProgress(0);
      setTrackToken(res.customers[0].token);
      setSupportToken(res.customers[0].token);
      flash('Seeded 2 riders, 1 restaurant, and 1 customer via /api/eval/actors');
    } catch (err) {
      fail(err);
    }
  };

  const placeDemoOrder = async () => {
    if (!actors) return;
    try {
      const cust = actors.customers[0];
      const rest = actors.restaurants[0];
      const created = await apiFetch<OrderResponse>('/api/orders', {
        method: 'POST',
        token: cust.token,
        headers: { 'Idempotency-Key': `ui-${Date.now()}` },
        body: JSON.stringify({
          restaurant_id: rest.id,
          items: [
            { name: 'Tandoori Paneer Pizza', price: 349, quantity: 1 },
            { name: 'Garlic Bread', price: 129, quantity: 1 },
          ],
          pickup: { lat: 12.9716, lng: 77.5946 },
          dropoff: { lat: 12.9896, lng: 77.6146 },
        }),
      });
      setOrder(created);
      setTrackOrderId(created.id);
      setSupportOrderId(created.id);
      setRiderOffers([]);
      setStepProgress(0);
      connectSse(created.id, cust.token);
      flash(`Placed order ${created.id} (total ₹${created.total})`);
    } catch (err) {
      fail(err);
    }
  };

  const sendDemoWebhook = async () => {
    if (!order) return;
    try {
      const rawBody = JSON.stringify({
        id: `evt_ui_${Date.now()}`,
        type: 'payment.succeeded',
        data: { order_id: order.id, amount: order.total },
      });
      const sig = await signWebhookHmac(DEFAULT_WEBHOOK_SECRET, rawBody);
      await apiFetch('/api/payments/webhook', {
        method: 'POST',
        headers: { 'X-Signature': sig },
        body: rawBody,
      });
      const updated = await apiFetch<OrderResponse>(`/api/orders/${order.id}`, {
        token: actors!.customers[0].token,
      });
      setOrder(updated);
      flash('Signed HMAC-SHA256 payment webhook processed');
    } catch (err) {
      fail(err);
    }
  };

  const getAssignedRider = () => {
    if (!actors || !order?.assigned_rider_id) return actors?.riders[0] ?? null;
    return actors.riders.find((r) => r.id === order.assigned_rider_id) ?? actors.riders[0];
  };

  const transitionDemo = async (status: OrderResponse['status'], actorRole: 'restaurant' | 'rider') => {
    if (!actors || !order) return;
    try {
      const assigned = getAssignedRider();
      const token = actorRole === 'restaurant' ? actors.restaurants[0].token : assigned!.token;
      const updated = await apiFetch<OrderResponse>(`/api/orders/${order.id}/status`, {
        method: 'POST',
        token,
        body: JSON.stringify({ status }),
      });
      setOrder(updated);
      flash(`Order transitioned → ${status}`);
    } catch (err) {
      fail(err);
    }
  };

  const acceptDemoOffer = async (item: { riderId: string; riderToken: string; offer: OfferItem }) => {
    if (!actors) return;
    try {
      await apiFetch(`/api/riders/${item.riderId}/offers/${item.offer.offer_id}/accept`, {
        method: 'POST',
        token: item.riderToken,
      });
      setRiderOffers([]);
      const updated = await apiFetch<OrderResponse>(`/api/orders/${item.offer.order_id}`, {
        token: actors.customers[0].token,
      });
      setOrder(updated);
      flash(`Rider ${item.riderId} accepted offer ${item.offer.offer_id}`);
    } catch (err) {
      fail(err);
    }
  };

  const declineDemoOffer = async (item: { riderId: string; riderToken: string; offer: OfferItem }) => {
    try {
      await apiFetch(`/api/riders/${item.riderId}/offers/${item.offer.offer_id}/decline`, {
        method: 'POST',
        token: item.riderToken,
      });
      setRiderOffers([]);
      flash(`Rider ${item.riderId} declined — re-dispatching to next rider`);
    } catch (err) {
      fail(err);
    }
  };

  const stepRiderCloser = async () => {
    if (!actors || !order) return;
    try {
      const rider = getAssignedRider();
      if (!rider) return;
      const next = Math.min(1, stepProgress + 0.25);
      const lat = order.pickup.lat + (order.dropoff.lat - order.pickup.lat) * next;
      const lng = order.pickup.lng + (order.dropoff.lng - order.pickup.lng) * next;
      await apiFetch(`/api/riders/${rider.id}/location`, {
        method: 'POST',
        token: rider.token,
        body: JSON.stringify({ lat, lng }),
      });
      setStepProgress(next);
      flash(`Rider ${rider.id} pinged (${lat.toFixed(4)}, ${lng.toFixed(4)}) — watch SSE ETA update!`);
    } catch (err) {
      fail(err);
    }
  };

  const askSupport = async () => {
    try {
      const res = await apiFetch<SupportResponse>('/api/support/ask', {
        method: 'POST',
        token: supportToken,
        body: JSON.stringify({ order_id: supportOrderId, question: supportQuestion }),
      });
      setSupportResult(res);
      flash('Grounded answer returned from real tool calls');
    } catch (err) {
      fail(err);
    }
  };

  const loginOrRegisterAdmin = async () => {
    try {
      let token: string;
      try {
        const res = await apiFetch<{ token: string }>('/api/auth/login', {
          method: 'POST',
          body: JSON.stringify({ email: adminEmail, password: adminPassword }),
        });
        token = res.token;
      } catch {
        const res = await apiFetch<{ token: string }>('/api/auth/register', {
          method: 'POST',
          body: JSON.stringify({ email: adminEmail, password: adminPassword, name: 'Ops Admin', role: 'ADMIN' }),
        });
        token = res.token;
      }
      setAdminToken(token);
      flash('Authenticated as Ops Admin');
      await refreshOps(token);
    } catch (err) {
      fail(err);
    }
  };

  const refreshOps = async (tok = adminToken) => {
    if (!tok) return;
    try {
      const [ov, rd, of, dl] = await Promise.all([
        apiFetch<Record<string, unknown>>('/api/ops/overview', { token: tok }),
        apiFetch<Array<Record<string, unknown>>>('/api/ops/riders', { token: tok }),
        apiFetch<Array<Record<string, unknown>>>('/api/ops/offers', { token: tok }),
        apiFetch<{ summary?: Record<string, number>; orders?: Array<Record<string, unknown>> }>('/api/ops/delays', { token: tok }),
      ]);
      setOpsOverview(ov);
      setOpsRiders(rd);
      setOpsOffers(of);
      setOpsDelays(dl);
    } catch (err) {
      fail(err);
    }
  };

  // Compute SVG map coordinates
  const mapCoords = useMemo(() => {
    if (!order) return null;
    const pts = [order.pickup, order.dropoff];
    if (order.rider_location) pts.push({ lat: order.rider_location.lat, lng: order.rider_location.lng });
    const lats = pts.map((p) => p.lat);
    const lngs = pts.map((p) => p.lng);
    const minLat = Math.min(...lats) - 0.004;
    const maxLat = Math.max(...lats) + 0.004;
    const minLng = Math.min(...lngs) - 0.004;
    const maxLng = Math.max(...lngs) + 0.004;
    const toXY = (p: { lat: number; lng: number }) => ({
      x: 40 + ((p.lng - minLng) / Math.max(0.0001, maxLng - minLng)) * 520,
      y: 250 - ((p.lat - minLat) / Math.max(0.0001, maxLat - minLat)) * 210,
    });
    return {
      pickup: toXY(order.pickup),
      dropoff: toXY(order.dropoff),
      rider: order.rider_location ? toXY(order.rider_location) : null,
    };
  }, [order]);

  const activeStepIdx = order ? STEPS.indexOf(order.status) : -1;

  return (
    <div className="app-shell">
      <header className="topbar">
        <div className="brand">
          <div className="brand-dot">T</div>
          <div>
            <h1>Tomato Dispatch</h1>
            <p>Async Dispatch · Live SSE Tracking · HMAC Payments · AI Support</p>
          </div>
        </div>

        <nav className="nav-tabs">
          <button className={`nav-tab ${tab === 'demo' ? 'active' : ''}`} onClick={() => setTab('demo')}>
            Demo Flow
          </button>
          <button className={`nav-tab ${tab === 'tracker' ? 'active' : ''}`} onClick={() => setTab('tracker')}>
            Live Tracker
          </button>
          <button className={`nav-tab ${tab === 'ops' ? 'active' : ''}`} onClick={() => setTab('ops')}>
            Ops Console
          </button>
          <button className={`nav-tab ${tab === 'support' ? 'active' : ''}`} onClick={() => setTab('support')}>
            AI Support
          </button>
        </nav>
      </header>

      {error && <div className="card" style={{ borderColor: 'rgba(239,68,68,0.5)', marginBottom: 14, color: '#fca5a5' }}>{error}</div>}
      {notice && <div className="card" style={{ borderColor: 'rgba(34,197,94,0.45)', marginBottom: 14, color: '#86efac' }}>{notice}</div>}

      {tab === 'demo' && (
        <div className="grid-2">
          <div className="card stack">
            <h2>
              <span>1. End-to-End Dispatch Controls</span>
              <a href="/docs" target="_blank" rel="noreferrer" className="badge badge-blue" style={{ textDecoration: 'none' }}>
                OpenAPI /docs ↗
              </a>
            </h2>

            <div className="row">
              <button className="btn btn-primary" onClick={seedDemoActors}>
                Seed Eval Actors
              </button>
              <button className="btn" disabled={!actors} onClick={placeDemoOrder}>
                Place Order (Idempotent)
              </button>
              <button className="btn" disabled={!order || order.payment_status === 'SUCCEEDED'} onClick={sendDemoWebhook}>
                Pay (Signed Webhook)
              </button>
            </div>

            {order && (
              <>
                <div className="row">
                  <button
                    className="btn"
                    disabled={order.status !== 'PLACED' || order.payment_status !== 'SUCCEEDED'}
                    onClick={() => transitionDemo('ACCEPTED', 'restaurant')}
                  >
                    Restaurant: ACCEPT
                  </button>
                  <button
                    className="btn"
                    disabled={order.status !== 'ACCEPTED'}
                    onClick={() => transitionDemo('READY', 'restaurant')}
                  >
                    Restaurant: READY (Enqueue Dispatch)
                  </button>
                </div>

                {riderOffers.length > 0 && (
                  <div className="card" style={{ background: 'var(--bg)', borderColor: 'rgba(245,158,11,0.5)' }}>
                    <div className="row" style={{ justifyContent: 'space-between' }}>
                      <div>
                        <span className="badge badge-amber">ACTIVE OFFER → {riderOffers[0].riderId}</span>
                        <div className="mono" style={{ marginTop: 6 }}>
                          {riderOffers[0].offer.offer_id} · {riderOffers[0].offer.distance_km ?? 0} km
                        </div>
                      </div>
                      <div className="row">
                        <button className="btn" onClick={() => declineDemoOffer(riderOffers[0])}>
                          Decline
                        </button>
                        <button className="btn btn-green" onClick={() => acceptDemoOffer(riderOffers[0])}>
                          Accept Offer
                        </button>
                      </div>
                    </div>
                  </div>
                )}

                <div className="row">
                  <button className="btn" disabled={!order.assigned_rider_id || order.status !== 'READY'} onClick={() => transitionDemo('PICKED_UP', 'rider')}>
                    Rider: PICKED_UP
                  </button>
                  <button className="btn" disabled={!order.assigned_rider_id || order.status === 'DELIVERED'} onClick={stepRiderCloser}>
                    Ping Rider Closer (+25%)
                  </button>
                  <button className="btn btn-green" disabled={order.status !== 'PICKED_UP'} onClick={() => transitionDemo('DELIVERED', 'rider')}>
                    Rider: DELIVERED
                  </button>
                </div>
              </>
            )}

            {order && (
              <div style={{ marginTop: 8 }}>
                <div className="row" style={{ justifyContent: 'space-between' }}>
                  <span className="mono">{order.id}</span>
                  <div className="row">
                    <span className={statusBadgeClass(order.payment_status)}>PAY: {order.payment_status}</span>
                    <span className={statusBadgeClass(order.status)}>{order.status}</span>
                  </div>
                </div>
                <div className="stepper">
                  {STEPS.map((s, idx) => (
                    <div
                      key={s}
                      className={`step-item ${idx < activeStepIdx ? 'done' : idx === activeStepIdx ? 'current' : ''}`}
                    >
                      {s}
                    </div>
                  ))}
                </div>
                <div className="muted">
                  Total: ₹{order.total} · Assigned Rider: <span className="mono">{order.assigned_rider_id || 'none'}</span> · ETA:{' '}
                  <strong>{formatEta(order.eta_seconds)}</strong>
                </div>
              </div>
            )}
          </div>

          <div className="card stack">
            <h2>
              <span>Live Route & Rider View</span>
              <span className={`badge ${sseConnected ? 'badge-green' : ''}`}>
                {sseConnected ? '● SSE LIVE' : '○ SSE IDLE'}
              </span>
            </h2>
            <svg viewBox="0 0 600 290" className="map-box">
              {mapCoords && (
                <>
                  <line
                    x1={mapCoords.pickup.x}
                    y1={mapCoords.pickup.y}
                    x2={mapCoords.dropoff.x}
                    y2={mapCoords.dropoff.y}
                    stroke="#3b82f6"
                    strokeWidth="2.5"
                    strokeDasharray="6 6"
                  />
                  <circle cx={mapCoords.pickup.x} cy={mapCoords.pickup.y} r="9" fill="#f59e0b" />
                  <text x={mapCoords.pickup.x + 14} y={mapCoords.pickup.y + 4} fill="#fde68a" fontSize="11">
                    Restaurant
                  </text>
                  <circle cx={mapCoords.dropoff.x} cy={mapCoords.dropoff.y} r="9" fill="#22c55e" />
                  <text x={mapCoords.dropoff.x + 14} y={mapCoords.dropoff.y + 4} fill="#bbf7d0" fontSize="11">
                    Customer
                  </text>
                  {mapCoords.rider && (
                    <g>
                      <circle cx={mapCoords.rider.x} cy={mapCoords.rider.y} r="16" fill="rgba(255,77,45,0.22)" />
                      <circle cx={mapCoords.rider.x} cy={mapCoords.rider.y} r="8" fill="#ff4d2d" stroke="#fff" strokeWidth="2" />
                      <text x={mapCoords.rider.x + 14} y={mapCoords.rider.y - 8} fill="#ff9f8e" fontSize="11" fontWeight="700">
                        Rider ({formatEta(order?.eta_seconds)})
                      </text>
                    </g>
                  )}
                </>
              )}
              {!mapCoords && (
                <text x="300" y="148" textAnchor="middle" fill="#6b7691" fontSize="13">
                  Seed actors and place an order to see live rider tracking
                </text>
              )}
            </svg>
            <div className="event-log">
              {sseEvents.map((ev, i) => (
                <div key={i} className="event-row">
                  <span>
                    <span className="badge badge-blue" style={{ marginRight: 8 }}>{ev.type}</span>
                    {ev.summary}
                  </span>
                  <span className="muted mono">{ev.time}</span>
                </div>
              ))}
            </div>
          </div>
        </div>
      )}

      {tab === 'tracker' && (
        <div className="card stack">
          <h2>Subscribe to Order SSE Stream</h2>
          <div className="grid-2">
            <input className="input" placeholder="Order ID (e.g. ord_...)" value={trackOrderId} onChange={(e) => setTrackOrderId(e.target.value)} />
            <input className="input" placeholder="JWT Token" value={trackToken} onChange={(e) => setTrackToken(e.target.value)} />
          </div>
          <div className="row">
            <button className="btn btn-primary" onClick={() => connectSse(trackOrderId, trackToken)}>
              Connect SSE
            </button>
            <span className={`badge ${sseConnected ? 'badge-green' : ''}`}>{sseConnected ? '● Connected' : '○ Disconnected'}</span>
            {order && <span className="badge badge-accent">ETA: {formatEta(order.eta_seconds)}</span>}
          </div>
          <div className="event-log">
            {sseEvents.map((ev, i) => (
              <div key={i} className="event-row">
                <span><strong>{ev.type}</strong> — {ev.summary}</span>
                <span className="muted mono">{ev.time}</span>
              </div>
            ))}
          </div>
        </div>
      )}

      {tab === 'ops' && (
        <div className="stack">
          <div className="card row">
            <input className="input" style={{ maxWidth: 240 }} placeholder="Admin Email" value={adminEmail} onChange={(e) => setAdminEmail(e.target.value)} />
            <input className="input" style={{ maxWidth: 180 }} type="password" placeholder="Password" value={adminPassword} onChange={(e) => setAdminPassword(e.target.value)} />
            <button className="btn btn-primary" onClick={loginOrRegisterAdmin}>Sign In / Init Admin</button>
            <button className="btn" disabled={!adminToken} onClick={() => refreshOps()}>Refresh</button>
          </div>

          {opsOverview && (
            <>
              <div className="grid-4">
                <div className="kpi">
                  <div className="kpi-label">Online Riders</div>
                  <div className="kpi-val">{String(opsOverview.online_riders)} / {String(opsOverview.total_riders)}</div>
                </div>
                <div className="kpi">
                  <div className="kpi-label">Unassigned READY</div>
                  <div className="kpi-val">{String(opsOverview.unassigned_ready_orders)}</div>
                </div>
                <div className="kpi">
                  <div className="kpi-label">Surge Multiplier</div>
                  <div className="kpi-val">{Number(opsOverview.surge_multiplier).toFixed(2)}×</div>
                </div>
                <div className="kpi">
                  <div className="kpi-label">Queue Depth / SSE</div>
                  <div className="kpi-val">{String(opsOverview.dispatch_queue_depth)} / {String(opsOverview.active_sse_connections)}</div>
                </div>
              </div>

              <div className="grid-2">
                <div className="card">
                  <h2>Fleet Capacity</h2>
                  <table className="table">
                    <thead><tr><th>Rider</th><th>Status</th><th>Load</th></tr></thead>
                    <tbody>
                      {opsRiders.slice(0, 20).map((r) => {
                        const load = Number(r.active_load || 0);
                        const cap = Math.max(1, Number(r.capacity || 1));
                        return (
                          <tr key={String(r.id)}>
                            <td className="mono">{String(r.id)}</td>
                            <td><span className={`badge ${r.online ? 'badge-green' : 'badge-red'}`}>{r.online ? 'ONLINE' : 'OFFLINE'}</span></td>
                            <td>
                              <div className="row">
                                <div className="cap-bar"><div className={`cap-fill ${load >= cap ? 'full' : ''}`} style={{ width: `${(load / cap) * 100}%` }} /></div>
                                <span className="mono">{load}/{cap}</span>
                              </div>
                            </td>
                          </tr>
                        );
                      })}
                    </tbody>
                  </table>
                </div>

                <div className="card stack">
                  <h2>Delay Classifications & Pending Offers</h2>
                  <div className="row">
                    {Object.entries(opsDelays?.summary || {}).map(([k, v]) => (
                      <span key={k} className="badge badge-amber">{k}: {v}</span>
                    ))}
                  </div>
                  <table className="table">
                    <thead><tr><th>Offer</th><th>Order</th><th>Rider</th><th>Dist</th></tr></thead>
                    <tbody>
                      {opsOffers.slice(0, 12).map((o) => (
                        <tr key={String(o.offer_id)}>
                          <td className="mono">{String(o.offer_id)}</td>
                          <td className="mono">{String(o.order_id)}</td>
                          <td className="mono">{String(o.rider_id)}</td>
                          <td>{String(o.distance_km)} km</td>
                        </tr>
                      ))}
                      {opsOffers.length === 0 && (
                        <tr><td colSpan={4} className="muted">No pending offers</td></tr>
                      )}
                    </tbody>
                  </table>
                </div>
              </div>
            </>
          )}
        </div>
      )}

      {tab === 'support' && (
        <div className="card stack">
          <h2>AI Support — Grounded in Real Tool Calls</h2>
          <div className="grid-2">
            <input className="input" placeholder="Order ID (e.g. ord_...)" value={supportOrderId} onChange={(e) => setSupportOrderId(e.target.value)} />
            <input className="input" placeholder="Customer/Restaurant/Admin JWT" value={supportToken} onChange={(e) => setSupportToken(e.target.value)} />
          </div>
          <div className="row">
            <input className="input" style={{ flex: 1 }} value={supportQuestion} onChange={(e) => setSupportQuestion(e.target.value)} />
            <button className="btn btn-primary" onClick={askSupport}>Ask Support</button>
          </div>
          {supportResult && (
            <div className="card" style={{ background: 'var(--bg)' }}>
              <div className="row" style={{ justifyContent: 'space-between', marginBottom: 8 }}>
                <span className={statusBadgeClass(supportResult.status)}>STATUS: {supportResult.status}</span>
                <span className="badge badge-amber">DELAY: {supportResult.delay_reason}</span>
                <span className="badge badge-blue">MODE: {supportResult.mode}</span>
              </div>
              <p style={{ margin: '8px 0 12px', lineHeight: 1.5 }}>{supportResult.answer}</p>
              <details>
                <summary className="muted" style={{ cursor: 'pointer' }}>
                  Inspect {supportResult.tool_calls.length} real tool call(s)
                </summary>
                <pre className="code">{JSON.stringify(supportResult.tool_calls, null, 2)}</pre>
              </details>
            </div>
          )}
        </div>
      )}
    </div>
  );
}
