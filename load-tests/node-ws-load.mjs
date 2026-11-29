#!/usr/bin/env node
/* =====================================================================
   Chat Flow WebSocket load test (Node.js 22+, zero dependencies)

   Phases:
     1. provision   - log in (or register) N test users over REST (session + CSRF, like a browser)
     2. rooms       - ensure R public rooms exist; every user joins room (i % R)
     3. connect     - open N authenticated WebSocket connections in ramped batches
     4. messaging   - an "active" subset sends CHAT_MESSAGEs to its room at a fixed rate;
                      every client acknowledges deliveries and measures end-to-end latency
     5. reconnect   - drop a fraction of the connections and reconnect them
     6. teardown    - close everything
   Server-side CPU, heap, DB pool and persistence latency are sampled from
   /api/admin/statistics when admin credentials are supplied.

   Usage:
     node load-tests/node-ws-load.mjs --connections 500 --rooms 10 --active 0.2 --rate 1 --duration 60
   Environment:
     CF_BASE (default http://localhost:8080), CF_ADMIN_USER / CF_ADMIN_PASS (optional),
     CF_LOAD_PASSWORD (password used for the generated load-test accounts)
   ===================================================================== */
import { writeFileSync, mkdirSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const args = Object.fromEntries(process.argv.slice(2).reduce((acc, a, i, arr) => {
  if (a.startsWith('--')) acc.push([a.slice(2), arr[i + 1] && !arr[i + 1].startsWith('--') ? arr[i + 1] : 'true']);
  return acc;
}, []));
const BASE = process.env.CF_BASE || args.base || 'http://localhost:8080';
const WS_URL = BASE.replace(/^http/, 'ws') + '/ws/chat';
const N = +(args.connections || 100);
const ROOMS = +(args.rooms || 10);
const ACTIVE = +(args.active || 0.2);
const RATE = +(args.rate || 1);                 // messages per second per active user
const DURATION = +(args.duration || 60);        // seconds of messaging
const RECONNECT = +(args.reconnect || 0.1);     // fraction reconnected in phase 5
const BATCH = +(args.batch || 50);              // connections opened per ramp step
// A fresh account/room prefix per run: reused accounts would receive (correct) offline replays of
// messages from earlier runs, which would distort latency and completeness figures.
const PREFIX = args.prefix || `lt${Date.now().toString(36)}_`;
const LABEL = args.label || `${N}-connections`;
const PASSWORD = process.env.CF_LOAD_PASSWORD || 'LoadTest2026x';
const HERE = dirname(fileURLToPath(import.meta.url));

const sleep = ms => new Promise(r => setTimeout(r, ms));
const now = () => performance.now();
function pct(arr, p) {
  if (!arr.length) return 0;
  const s = [...arr].sort((a, b) => a - b);
  return +s[Math.min(s.length - 1, Math.ceil(p * s.length) - 1)].toFixed(2);
}
const avg = arr => arr.length ? +(arr.reduce((a, b) => a + b, 0) / arr.length).toFixed(2) : 0;
async function pool(items, concurrency, fn) {
  const out = new Array(items.length);
  let i = 0;
  await Promise.all(Array.from({ length: concurrency }, async () => {
    while (i < items.length) { const k = i++; out[k] = await fn(items[k], k); }
  }));
  return out;
}

// ------------------------------------------------------------------ HTTP session client
class Session {
  constructor() { this.jar = new Map(); }
  cookieHeader() { return [...this.jar].map(([k, v]) => `${k}=${v}`).join('; '); }
  absorb(res) {
    for (const c of res.headers.getSetCookie()) {
      const [pair, ...attrs] = c.split(';');
      const eq = pair.indexOf('=');
      const name = pair.slice(0, eq).trim(), value = pair.slice(eq + 1).trim();
      if (!value || attrs.some(a => /max-age=0/i.test(a))) this.jar.delete(name); else this.jar.set(name, value);
    }
  }
  async req(method, path, body) {
    if (method !== 'GET' && !this.jar.has('XSRF-TOKEN')) {
      this.absorb(await fetch(BASE + '/api/auth/csrf', { headers: { Cookie: this.cookieHeader() } }));
    }
    const headers = { Accept: 'application/json', Cookie: this.cookieHeader() };
    if (method !== 'GET') headers['X-XSRF-TOKEN'] = this.jar.get('XSRF-TOKEN');
    if (body !== undefined) headers['Content-Type'] = 'application/json';
    const res = await fetch(BASE + path, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
    this.absorb(res);
    const json = await res.json().catch(() => null);
    return { status: res.status, data: json && json.data, error: json && json.error };
  }
}

async function loginOrRegister(username) {
  const s = new Session();
  let r = await s.req('POST', '/api/auth/login', { identifier: username, password: PASSWORD });
  if (r.status === 401) {
    r = await s.req('POST', '/api/auth/register', {
      username, email: `${username}@load.test`, password: PASSWORD, confirmPassword: PASSWORD, displayName: username,
    });
  }
  if (r.status !== 200 && r.status !== 201) throw new Error(`auth ${username}: ${r.status} ${JSON.stringify(r.error)}`);
  s.userId = r.data.id;
  s.username = username;
  return s;
}

// ------------------------------------------------------------------ metrics
const m = {
  connectOk: 0, connectFail: 0, connectMs: [], failures: {},
  sent: 0, acked: 0, received: 0, replayed: 0, errors: 0, latencies: [], ackMs: [],
  reconnectOk: 0, reconnectFail: 0, unexpectedCloses: 0, serverSamples: [],
};
const fail = (k) => { m.failures[k] = (m.failures[k] || 0) + 1; };

// ------------------------------------------------------------------ WebSocket client
class Client {
  constructor(session, roomId, active) {
    this.s = session; this.roomId = roomId; this.active = active;
    this.pendingAcks = new Map(); this.deliver = []; this.closing = false;
  }
  connect() {
    return new Promise((resolve) => {
      const t0 = now();
      let settled = false;
      const ws = new WebSocket(WS_URL, { headers: { Cookie: this.s.cookieHeader() } });
      this.ws = ws;
      const timer = setTimeout(() => { if (!settled) { settled = true; fail('timeout'); try { ws.close(); } catch { } resolve(false); } }, 15000);
      ws.onmessage = (ev) => {
        let f; try { f = JSON.parse(ev.data); } catch { return; }
        if (f.type === 'CONNECTED' && !settled) {
          settled = true; clearTimeout(timer); m.connectMs.push(now() - t0); resolve(true);
          this.hb = setInterval(() => this.send({ type: 'HEARTBEAT', clientTime: Date.now() }), 25000);
          this.ackTimer = setInterval(() => this.flushDelivered(), 250);
        } else if (f.type === 'CHAT_MESSAGE' && f.replay) {
          m.replayed++;
          if (f.senderId !== this.s.userId) this.deliver.push(f.messageId);
        } else if (f.type === 'CHAT_MESSAGE') {
          m.received++;
          const ts = /^lt (\d+)/.exec(f.content || '');
          if (ts) m.latencies.push(Date.now() - +ts[1]);
          if (f.senderId !== this.s.userId) this.deliver.push(f.messageId);
        } else if (f.type === 'MESSAGE_ACK') {
          const t = this.pendingAcks.get(f.clientMessageId);
          if (t !== undefined) { m.acked++; m.ackMs.push(now() - t); this.pendingAcks.delete(f.clientMessageId); }
        } else if (f.type === 'ERROR') {
          m.errors++; fail('ws-' + f.code);
        }
      };
      ws.onclose = (ev) => {
        clearInterval(this.hb); clearInterval(this.ackTimer);
        if (!settled) { settled = true; clearTimeout(timer); fail('close-' + ev.code); resolve(false); }
        else if (!this.closing) { m.unexpectedCloses++; fail('dropped-' + ev.code); }
      };
      ws.onerror = () => { /* close follows */ };
    });
  }
  send(frame) { if (this.ws && this.ws.readyState === 1) { this.ws.send(JSON.stringify(frame)); return true; } return false; }
  flushDelivered() {
    if (!this.deliver.length) return;
    const ids = this.deliver.splice(0, 100);
    this.send({ type: 'MESSAGE_DELIVERED', messageIds: ids });
  }
  chat() {
    const id = crypto.randomUUID();
    if (this.send({ type: 'CHAT_MESSAGE', roomId: this.roomId, clientMessageId: id, content: `lt ${Date.now()} load message` })) {
      m.sent++; this.sentCount = (this.sentCount || 0) + 1; this.pendingAcks.set(id, now());
    }
  }
  close() { this.closing = true; try { this.ws.close(1000, 'done'); } catch { } }
}

// ------------------------------------------------------------------ server sampling
let admin = null;
async function sampleServer(phase) {
  if (!admin) return null;
  const r = await admin.req('GET', '/api/admin/statistics').catch(() => null);
  if (!r || r.status !== 200) return null;
  const s = {
    phase, at: new Date().toISOString(),
    connections: r.data.websocket.activeConnections, onlineUsers: r.data.websocket.onlineUsers,
    cpuPct: r.data.jvm.processCpuLoadPct, systemCpuPct: r.data.jvm.systemCpuLoadPct,
    heapUsedMb: r.data.jvm.heapUsedMb, threads: r.data.jvm.threads,
    dbActive: r.data.database.activeConnections, dbWaiting: r.data.database.threadsAwaitingConnection,
    dbProbeMs: r.data.database.probeQueryMs,
    persistP95Ms: r.data.latency.persist.p95Ms, persistAvgMs: r.data.latency.persist.avgMs,
    fanoutP95Ms: r.data.latency.fanout.p95Ms, fanoutQueue: r.data.websocket.fanoutQueueDepth,
  };
  m.serverSamples.push(s);
  return s;
}

// ------------------------------------------------------------------ run
async function main() {
  console.log(`Chat Flow load test "${LABEL}": ${N} connections, ${ROOMS} rooms, ${Math.round(N * ACTIVE)} active senders @ ${RATE} msg/s for ${DURATION}s against ${BASE}`);
  if (process.env.CF_ADMIN_USER && process.env.CF_ADMIN_PASS) {
    admin = new Session();
    const r = await admin.req('POST', '/api/auth/login', { identifier: process.env.CF_ADMIN_USER, password: process.env.CF_ADMIN_PASS });
    if (r.status !== 200) { console.warn('Admin login failed; server metrics disabled'); admin = null; }
  }
  await sampleServer('baseline');

  // 1. provision
  let t = now();
  const sessions = await pool(Array.from({ length: N }, (_, i) => PREFIX + i), 20, u => loginOrRegister(u));
  const provisionS = (now() - t) / 1000;
  console.log(`provisioned ${sessions.length} sessions in ${provisionS.toFixed(1)}s`);

  // 2. rooms
  const owner = sessions[0];
  const roomIds = [];
  const mine = await owner.req('GET', '/api/rooms?scope=mine');
  for (let k = 0; k < ROOMS; k++) {
    const name = `${PREFIX}room-${k}`;
    let room = (mine.data || []).find(r => r.name === name);
    if (!room) {
      const c = await owner.req('POST', '/api/rooms', { name, description: 'load test room', visibility: 'PUBLIC' });
      if (c.status !== 201) throw new Error('create room failed ' + JSON.stringify(c.error));
      room = c.data;
    }
    roomIds.push(room.id);
  }
  await pool(sessions, 20, (s, i) => s.req('POST', `/api/rooms/${roomIds[i % ROOMS]}/join`));
  console.log(`rooms ready: ${roomIds.join(', ')}`);

  // 3. connect (ramped)
  const activeCount = Math.round(N * ACTIVE);
  const clients = sessions.map((s, i) => new Client(s, roomIds[i % ROOMS], i < activeCount));
  t = now();
  for (let i = 0; i < clients.length; i += BATCH) {
    const results = await Promise.all(clients.slice(i, i + BATCH).map(c => c.connect()));
    results.forEach(ok => ok ? m.connectOk++ : m.connectFail++);
  }
  const connectS = (now() - t) / 1000;
  await sleep(2000);
  const connected = await sampleServer('connected');
  console.log(`connected ${m.connectOk}/${N} (failed ${m.connectFail}) in ${connectS.toFixed(1)}s; server reports ${connected ? connected.connections : '?'} open connections`);

  // 4. messaging
  const senders = clients.filter(c => c.active && c.ws && c.ws.readyState === 1);
  const sampler = setInterval(() => sampleServer('messaging'), 5000);
  t = now();
  const end = Date.now() + DURATION * 1000;
  const interval = 1000 / RATE;
  await Promise.all(senders.map(async (c, idx) => {
    await sleep((idx / senders.length) * interval); // spread sends evenly
    while (Date.now() < end) { c.chat(); await sleep(interval); }
  }));
  const messagingS = (now() - t) / 1000;
  await sleep(5000); // drain
  clearInterval(sampler);
  await sampleServer('after-messaging');
  // Every room message is fanned out to every member of that room (the sender's own socket included).
  // Client 0 created every room, so it is a member (and receiver) of all of them.
  const roomSize = roomIds.map((_, k) => clients.filter((c, i) => (i % ROOMS === k || i === 0) && c.ws && c.ws.readyState === 1).length);
  const expectedFrames = senders.reduce((acc, c) => acc + (c.sentCount || 0) * roomSize[roomIds.indexOf(c.roomId)], 0);
  const receivedDuringMessaging = m.received;
  console.log(`messaging done: sent ${m.sent}, acked ${m.acked}, received ${m.received}, errors ${m.errors}`);

  // 5. reconnect
  const toCycle = clients.filter(c => c.ws && c.ws.readyState === 1).slice(0, Math.round(N * RECONNECT));
  toCycle.forEach(c => c.close());
  await sleep(1500);
  const rc = await Promise.all(toCycle.map(c => { c.closing = false; return c.connect(); }));
  rc.forEach(ok => ok ? m.reconnectOk++ : m.reconnectFail++);
  await sleep(1500);
  await sampleServer('after-reconnect');
  console.log(`reconnect: ${m.reconnectOk}/${toCycle.length} succeeded`);

  // 6. teardown
  clients.forEach(c => c.close());
  await sleep(3000);
  await sampleServer('after-teardown');

  const msgSamples = m.serverSamples.filter(s => s.phase === 'messaging');
  const peak = (k) => msgSamples.length ? Math.max(...msgSamples.map(s => s[k] ?? 0)) : null;
  const result = {
    label: LABEL, base: BASE, startedAt: new Date().toISOString(), accountPrefix: PREFIX,
    config: { connections: N, rooms: ROOMS, roomSize, activeSenders: senders.length, ratePerSender: RATE, durationS: DURATION, reconnectFraction: RECONNECT },
    connections: {
      attempted: N, succeeded: m.connectOk, failed: m.connectFail,
      failureRatePct: +(m.connectFail / N * 100).toFixed(2),
      rampSeconds: +connectS.toFixed(2), connectMs: { avg: avg(m.connectMs), p50: pct(m.connectMs, .5), p95: pct(m.connectMs, .95), max: pct(m.connectMs, 1) },
      serverReportedOpen: connected ? connected.connections : null,
      unexpectedCloses: m.unexpectedCloses,
    },
    messaging: {
      sent: m.sent, acknowledged: m.acked, errors: m.errors,
      framesExpected: expectedFrames, framesReceived: receivedDuringMessaging, offlineReplayFrames: m.replayed,
      deliveryCompletenessPct: expectedFrames ? +(receivedDuringMessaging / expectedFrames * 100).toFixed(2) : 0,
      errorRatePct: m.sent ? +(m.errors / m.sent * 100).toFixed(3) : 0,
      inboundMsgPerSec: +(m.sent / messagingS).toFixed(1),
      deliveredFramesPerSec: +(receivedDuringMessaging / messagingS).toFixed(1),
      ackLatencyMs: { avg: avg(m.ackMs), p50: pct(m.ackMs, .5), p95: pct(m.ackMs, .95), p99: pct(m.ackMs, .99), max: pct(m.ackMs, 1) },
      deliveryLatencyMs: { samples: m.latencies.length, avg: avg(m.latencies), p50: pct(m.latencies, .5), p95: pct(m.latencies, .95), p99: pct(m.latencies, .99), max: pct(m.latencies, 1) },
    },
    reconnect: { attempted: toCycle.length, succeeded: m.reconnectOk, failed: m.reconnectFail },
    server: {
      peakProcessCpuPct: peak('cpuPct'), peakSystemCpuPct: peak('systemCpuPct'), peakHeapUsedMb: peak('heapUsedMb'),
      peakThreads: peak('threads'), peakDbActive: peak('dbActive'), peakDbWaiting: peak('dbWaiting'),
      peakDbProbeMs: peak('dbProbeMs'), persistP95MsAtEnd: m.serverSamples.at(-1)?.persistP95Ms ?? null,
      persistAvgMsAtEnd: m.serverSamples.at(-1)?.persistAvgMs ?? null, peakFanoutQueue: peak('fanoutQueue'),
      samples: m.serverSamples,
    },
    failures: m.failures,
    provisionSeconds: +provisionS.toFixed(1),
  };
  mkdirSync(join(HERE, 'results'), { recursive: true });
  const file = join(HERE, 'results', `${LABEL}.json`);
  writeFileSync(file, JSON.stringify(result, null, 2));
  console.log(JSON.stringify({ connections: result.connections, messaging: result.messaging, reconnect: result.reconnect,
    server: { ...result.server, samples: undefined } }, null, 2));
  console.log('results written to ' + file);
  process.exit(0);
}

main().catch(e => { console.error(e); process.exit(1); });
