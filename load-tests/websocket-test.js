/* =====================================================================
   Chat Flow - k6 WebSocket load test

   k6 run -e BASE=http://localhost:8080 -e VUS=500 -e DURATION=60s load-tests/websocket-test.js

   Each virtual user: logs in (registering on first run) with session + CSRF, joins a room,
   opens a WebSocket, sends chat messages at MSG_INTERVAL_MS (only the ACTIVE fraction of VUs),
   acknowledges deliveries, heartbeats, and measures end-to-end latency from the timestamp
   embedded in the message text. Stages ramp 100 -> 250 -> 500 connections.

   NOTE: The benchmark numbers in docs/performance-report.md were produced with the dependency-free
   Node runner (load-tests/node-ws-load.mjs) because k6 was not installed on the test machine. This k6
   script implements the same scenario for environments that have k6.
   ===================================================================== */
import http from 'k6/http';
import ws from 'k6/ws';
import { check, sleep } from 'k6';
import { Counter, Rate, Trend } from 'k6/metrics';

const BASE = __ENV.BASE || 'http://localhost:8080';
const WS = BASE.replace(/^http/, 'ws') + '/ws/chat';
const PASSWORD = __ENV.CF_LOAD_PASSWORD || 'LoadTest2026x';
const ROOMS = parseInt(__ENV.ROOMS || '10');
const ACTIVE = parseFloat(__ENV.ACTIVE || '0.2');
const MSG_INTERVAL_MS = parseInt(__ENV.MSG_INTERVAL_MS || '1000');
const HOLD_SECONDS = parseInt(__ENV.HOLD_SECONDS || '60');

export const options = {
  scenarios: {
    connections: {
      executor: 'ramping-vus',
      startVUs: 0,
      stages: [
        { duration: '20s', target: 100 },
        { duration: '20s', target: 250 },
        { duration: '30s', target: parseInt(__ENV.VUS || '500') },
        { duration: __ENV.DURATION || '60s', target: parseInt(__ENV.VUS || '500') },
        { duration: '10s', target: 0 },
      ],
      gracefulRampDown: '15s',
    },
  },
  thresholds: {
    ws_connect_success: ['rate>0.99'],
    chat_delivery_latency_ms: ['p(95)<500'],
  },
};

const connectSuccess = new Rate('ws_connect_success');
const deliveryLatency = new Trend('chat_delivery_latency_ms', true);
const ackLatency = new Trend('chat_ack_latency_ms', true);
const sent = new Counter('chat_messages_sent');
const received = new Counter('chat_messages_received');
const wsErrors = new Counter('ws_errors');

function cookieHeader(jar) {
  return Object.entries(jar).map(([k, v]) => `${k}=${v}`).join('; ');
}

function absorb(jar, res) {
  for (const [name, list] of Object.entries(res.cookies || {})) {
    if (list.length) jar[name] = list[0].value;
  }
}

function login(username) {
  const jar = {};
  absorb(jar, http.get(`${BASE}/api/auth/csrf`));
  const headers = () => ({ 'Content-Type': 'application/json', 'X-XSRF-TOKEN': jar['XSRF-TOKEN'], Cookie: cookieHeader(jar) });
  let res = http.post(`${BASE}/api/auth/login`, JSON.stringify({ identifier: username, password: PASSWORD }), { headers: headers() });
  if (res.status === 401) {
    res = http.post(`${BASE}/api/auth/register`, JSON.stringify({
      username, email: `${username}@load.test`, password: PASSWORD, confirmPassword: PASSWORD,
    }), { headers: headers() });
  }
  absorb(jar, res);
  check(res, { 'authenticated': r => r.status === 200 || r.status === 201 });
  return { jar, headers, userId: res.json('data.id') };
}

function ensureRoom(session, k) {
  const name = `lt-room-${k}`;
  const list = http.get(`${BASE}/api/rooms?q=${name}`, { headers: { Cookie: cookieHeader(session.jar) } });
  const items = list.json('data.items') || [];
  const found = items.find(r => r.name === name);
  if (found) return found.id;
  const created = http.post(`${BASE}/api/rooms`, JSON.stringify({ name, visibility: 'PUBLIC' }), { headers: session.headers() });
  return created.json('data.id') || ensureRoom(session, k);
}

export default function () {
  const vu = __VU - 1;
  const session = login(`lt_user_${vu}`);
  const roomId = ensureRoom(session, vu % ROOMS);
  http.post(`${BASE}/api/rooms/${roomId}/join`, '{}', { headers: session.headers() });
  const active = vu < Math.round(parseInt(__ENV.VUS || '500') * ACTIVE);

  const res = ws.connect(WS, { headers: { Cookie: cookieHeader(session.jar) } }, (socket) => {
    const pending = {};
    socket.on('open', () => {
      connectSuccess.add(true);
      socket.setInterval(() => socket.send(JSON.stringify({ type: 'HEARTBEAT', clientTime: Date.now() })), 25000);
      if (active) {
        socket.setInterval(() => {
          const id = `${vu}-${Date.now()}-${Math.random().toString(36).slice(2, 8)}`;
          pending[id] = Date.now();
          socket.send(JSON.stringify({ type: 'CHAT_MESSAGE', roomId, clientMessageId: id, content: `lt ${Date.now()} k6` }));
          sent.add(1);
        }, MSG_INTERVAL_MS);
      }
      socket.setTimeout(() => socket.close(), HOLD_SECONDS * 1000);
    });
    socket.on('message', (data) => {
      const f = JSON.parse(data);
      if (f.type === 'CHAT_MESSAGE') {
        received.add(1);
        const m = /^lt (\d+)/.exec(f.content || '');
        if (m) deliveryLatency.add(Date.now() - parseInt(m[1]));
        if (f.senderId !== session.userId) socket.send(JSON.stringify({ type: 'MESSAGE_DELIVERED', messageId: f.messageId }));
      } else if (f.type === 'MESSAGE_ACK' && pending[f.clientMessageId]) {
        ackLatency.add(Date.now() - pending[f.clientMessageId]);
        delete pending[f.clientMessageId];
      } else if (f.type === 'ERROR') {
        wsErrors.add(1);
      }
    });
    socket.on('error', () => wsErrors.add(1));
  });
  if (!res || res.status !== 101) connectSuccess.add(false);
  sleep(1);
}
