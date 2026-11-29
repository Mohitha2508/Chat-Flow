/* =====================================================================
   ChatSocket - native WebSocket client for /ws/chat
   - reconnect with exponential backoff + jitter
   - application heartbeat every 25 s, dead-connection detection
   - outbox: messages typed while offline are resent on reconnect with the
     SAME clientMessageId, so the server's idempotency check prevents duplicates
   - batched MESSAGE_DELIVERED acknowledgements
   ===================================================================== */
class ChatSocket {
  constructor() {
    this.ws = null;
    this.handlers = {};
    this.attempt = 0;
    this.manualClose = false;
    this.heartbeatTimer = null;
    this.watchdogTimer = null;
    this.lastFrameAt = 0;
    this.outbox = new Map();          // clientMessageId -> frame (awaiting MESSAGE_ACK)
    this.pendingDelivered = new Set();
    this.deliveredTimer = null;
    this.state = 'idle';
  }

  on(type, fn) { (this.handlers[type] = this.handlers[type] || []).push(fn); return this; }

  emit(type, data) { (this.handlers[type] || []).forEach(fn => { try { fn(data); } catch (e) { console.error(e); } }); }

  connect() {
    this.manualClose = false;
    const proto = location.protocol === 'https:' ? 'wss://' : 'ws://';
    this.setState('connecting');
    const ws = new WebSocket(proto + location.host + '/ws/chat');
    this.ws = ws;

    ws.onopen = () => {
      this.attempt = 0;
      this.lastFrameAt = Date.now();
      this.setState('open');
      this.startHeartbeat();
      // Re-send anything that was not acknowledged before the disconnect (idempotent).
      for (const frame of this.outbox.values()) ws.send(JSON.stringify(frame));
    };

    ws.onmessage = (ev) => {
      this.lastFrameAt = Date.now();
      let msg;
      try { msg = JSON.parse(ev.data); } catch (e) { return; }
      if (msg.type === 'MESSAGE_ACK' && msg.clientMessageId) this.outbox.delete(msg.clientMessageId);
      if (msg.type === 'ERROR' && msg.clientMessageId) this.outbox.delete(msg.clientMessageId);
      this.emit(msg.type, msg);
      this.emit('*', msg);
    };

    ws.onclose = (ev) => {
      this.stopHeartbeat();
      this.setState('closed');
      this.emit('close', ev);
      if (this.manualClose) return;
      // 4401/4403: our server closed the socket because the session ended or the account was disabled.
      // 1008 can also mean the HTTP session was invalidated; scheduleReconnect() re-checks auth first.
      if (ev.code === 4401 || ev.code === 4403) { this.emit('session-ended', ev); return; }
      if (ev.code === 4429) { this.emit('too-many', ev); }
      this.scheduleReconnect();
    };

    ws.onerror = () => { /* onclose follows */ };
  }

  scheduleReconnect() {
    const base = Math.min(30000, 1000 * Math.pow(2, this.attempt++));
    const delay = base / 2 + Math.random() * base / 2;
    this.setState('reconnecting', Math.round(delay / 1000));
    setTimeout(async () => {
      // A failed handshake (e.g. expired session) looks like a plain close; check auth first.
      try {
        await CF.api.get('/api/auth/me', { allow401: true });
      } catch (e) {
        if (e.status === 401) { this.emit('session-ended', { code: 4401 }); return; }
      }
      this.connect();
    }, delay);
  }

  setState(state, info) { this.state = state; this.emit('state', { state, info }); }

  isOpen() { return this.ws && this.ws.readyState === WebSocket.OPEN; }

  send(frame) {
    if (this.isOpen()) { this.ws.send(JSON.stringify(frame)); return true; }
    return false;
  }

  /** Chat messages are tracked until the server acknowledges them. */
  sendChat(frame) {
    this.outbox.set(frame.clientMessageId, frame);
    this.send(frame);
  }

  ackDelivered(messageId) {
    this.pendingDelivered.add(messageId);
    if (this.deliveredTimer) return;
    this.deliveredTimer = setTimeout(() => {
      const ids = Array.from(this.pendingDelivered).slice(0, 100);
      ids.forEach(id => this.pendingDelivered.delete(id));
      this.deliveredTimer = null;
      if (ids.length) this.send({ type: 'MESSAGE_DELIVERED', messageIds: ids });
      if (this.pendingDelivered.size) this.ackDelivered(Array.from(this.pendingDelivered)[0]);
    }, 150);
  }

  startHeartbeat() {
    this.stopHeartbeat();
    this.heartbeatTimer = setInterval(() => this.send({ type: 'HEARTBEAT', clientTime: Date.now() }), 25000);
    // No frame for 60 s (heartbeat replies included) means the link is dead even if not closed.
    this.watchdogTimer = setInterval(() => {
      if (Date.now() - this.lastFrameAt > 60000 && this.ws) { try { this.ws.close(4000, 'watchdog'); } catch (e) { /* */ } }
    }, 10000);
  }

  stopHeartbeat() {
    clearInterval(this.heartbeatTimer);
    clearInterval(this.watchdogTimer);
  }

  close() {
    this.manualClose = true;
    this.stopHeartbeat();
    if (this.ws) this.ws.close(1000, 'bye');
  }
}
