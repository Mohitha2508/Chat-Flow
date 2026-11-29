/* Admin dashboard: statistics, system health, reports moderation, user management, live connections. */
(async () => {
  'use strict';
  const { api, h, $, icon, clear, avatar, toast, errorMessage } = CF;
  const me = await CF.requireAuth();
  CF.setupNav(me);
  CF.keepSessionAlive();
  if (me.role !== 'ADMIN') { $('#denied').classList.remove('hidden'); return; }
  $('#adminRoot').classList.remove('hidden');

  const usersState = { page: 0, q: '', totalPages: 1 };

  function statCard(ic, label, value, color) {
    return h('div', { class: 'col-6 col-md-4 col-xl-3' }, h('div', { class: 'card-cf stat-card' },
      h('div', { class: 'sc-icon' }, icon(ic)),
      h('div', null, h('div', { class: 'sc-value' }, typeof value === 'number' ? value.toLocaleString() : value), h('div', { class: 'sc-label' }, label))));
  }

  function kv(label, value) { return h('div', { class: 'kv' }, h('span', null, label), h('span', { class: 'fw-600' }, String(value))); }

  async function loadDashboard() {
    try {
      const [d, s] = await Promise.all([api.get('/api/admin/dashboard'), api.get('/api/admin/statistics')]);
      const cards = clear($('#statCards'));
      cards.append(
        statCard('people-fill', 'Total users', d.totalUsers),
        statCard('broadcast', 'Users online now', d.onlineUsers),
        statCard('plug-fill', 'Open WebSocket connections', d.activeConnections),
        statCard('chat-text-fill', 'Total messages', d.totalMessages),
        statCard('calendar-day', 'Messages today (UTC)', d.messagesToday),
        statCard('grid-fill', 'Active rooms', d.activeRooms),
        statCard('flag-fill', 'Open reports', d.openReports),
        statCard('trash-fill', 'Deleted messages', d.deletedMessages));

      const max = Math.max(1, ...s.messagesPerDay.map(x => x.count));
      const chart = clear($('#chart'));
      s.messagesPerDay.forEach(x => {
        const fill = h('span', { class: 'fill', title: `${x.count} messages` });
        fill.style.height = Math.max(2, (x.count / max) * 140) + 'px';
        chart.appendChild(h('div', { class: 'bar' }, h('small', { class: 'fw-600' }, String(x.count)), fill,
          h('small', null, new Date(x.date + 'T00:00:00Z').toLocaleDateString([], { weekday: 'short', timeZone: 'UTC' }))));
      });

      const j = s.jvm, db = s.database;
      clear($('#health')).append(
        kv('Uptime', fmtUptime(s.uptimeSeconds)),
        kv('Process CPU', (j.processCpuLoadPct ?? 'n/a') + ' %'),
        kv('System CPU', (j.systemCpuLoadPct ?? 'n/a') + ' %'),
        kv('Heap used / max', `${j.heapUsedMb} / ${j.heapMaxMb} MB`),
        kv('JVM threads', j.threads),
        kv('DB pool (active / idle / max)', `${db.activeConnections ?? '-'} / ${db.idleConnections ?? '-'} / ${db.maxPoolSize ?? '-'}`),
        kv('Threads waiting for DB', db.threadsAwaitingConnection ?? '-'),
        kv('DB probe query', db.probeQueryMs + ' ms'));

      const lat = s.latency;
      const row = (name, x) => h('tr', null, h('td', null, name), h('td', null, x.samples), h('td', null, x.avgMs), h('td', null, x.p50Ms), h('td', null, x.p95Ms), h('td', null, x.p99Ms), h('td', null, x.maxMs));
      clear($('#latency')).appendChild(h('table', { class: 'table table-cf table-sm' },
        h('thead', null, h('tr', null, ['Stage', 'n', 'avg', 'p50', 'p95', 'p99', 'max'].map(t => h('th', null, t)))),
        h('tbody', null, row('Persist (DB)', lat.persist), row('Fan-out', lat.fanout), row('Delivery ack (e2e)', lat.deliveryAck))));
      $('#latency').appendChild(h('div', { class: 'small text-muted-cf' }, 'Milliseconds. Delivery ack = message creation until the recipient\'s client acknowledged it.'));

      const w = s.websocket;
      clear($('#wsStats')).append(
        kv('Open connections / online users', `${w.activeConnections} / ${w.onlineUsers}`),
        kv('Frames in / out', `${w.framesIn.toLocaleString()} / ${w.framesOut.toLocaleString()}`),
        kv('Messages persisted', w.messagesPersisted.toLocaleString()),
        kv('Duplicate submissions (idempotent)', w.duplicateSubmissions),
        kv('Delivery / read acks', `${w.deliveryAcks} / ${w.readAcks}`),
        kv('Connections opened / closed / rejected', `${w.connectionsOpened} / ${w.connectionsClosed} / ${w.connectionsRejected}`),
        kv('Stale sessions closed', w.staleSessionsClosed),
        kv('Rate limited / protocol errors / send failures', `${w.rateLimited} / ${w.protocolErrors} / ${w.sendFailures}`),
        kv('Fan-out pool (active / size / queued)', `${w.fanoutPoolActive} / ${w.fanoutPoolSize} / ${w.fanoutQueueDepth}`));
      $('#refreshed').textContent = 'Updated ' + new Date().toLocaleTimeString();
    } catch (e) { toast(errorMessage(e), 'error'); }
  }

  function fmtUptime(s) {
    const d = Math.floor(s / 86400), hh = Math.floor(s % 86400 / 3600), m = Math.floor(s % 3600 / 60);
    return (d ? d + 'd ' : '') + hh + 'h ' + m + 'm';
  }

  async function loadReports() {
    const status = $('#reportStatus').value;
    try {
      const page = await api.get('/api/admin/reports?size=50' + (status ? '&status=' + status : ''));
      const t = clear($('#reportsTable'));
      t.appendChild(h('thead', null, h('tr', null, ['Reported', 'Message', 'Sender', 'Reporter', 'Reason', 'Status', ''].map(x => h('th', null, x)))));
      const body = h('tbody');
      if (!page.items.length) body.appendChild(h('tr', null, h('td', { colspan: '7', class: 'text-muted-cf text-center py-4' }, 'No reports.')));
      page.items.forEach(r => body.appendChild(h('tr', null,
        h('td', { class: 'small' }, CF.fmtRelative(r.createdAt)),
        h('td', { class: 'small text-break' }, r.messageDeleted ? h('em', { class: 'text-muted-cf' }, '(deleted) ') : null, (r.messageContent || '').slice(0, 160)),
        h('td', null, '@' + r.senderUsername),
        h('td', null, '@' + r.reporterUsername),
        h('td', { class: 'small' }, r.reason),
        h('td', null, h('span', { class: 'badge badge-soft' }, r.status)),
        h('td', { class: 'text-end text-nowrap' }, r.status === 'OPEN' ? [
          h('button', { class: 'btn btn-outline-danger btn-sm me-1', onclick: () => resolve(r, 'DELETE_MESSAGE') }, icon('trash', 'me-1'), 'Delete msg'),
          h('button', { class: 'btn btn-soft btn-sm', onclick: () => resolve(r, 'DISMISS') }, 'Dismiss')] : null))));
      t.appendChild(body);
    } catch (e) { toast(errorMessage(e), 'error'); }
  }

  async function resolve(r, action) {
    if (action === 'DELETE_MESSAGE' && !await CF.confirmDialog('Delete the reported message for everyone?', 'Delete')) return;
    try { await api.post(`/api/admin/reports/${r.id}/resolve`, { action }); toast('Report resolved', 'success'); loadReports(); loadDashboard(); }
    catch (e) { toast(errorMessage(e), 'error'); }
  }

  async function loadUsers() {
    try {
      const page = await api.get(`/api/admin/users?size=15&page=${usersState.page}` + (usersState.q ? '&q=' + encodeURIComponent(usersState.q) : ''));
      usersState.totalPages = page.totalPages;
      const t = clear($('#usersTable'));
      t.appendChild(h('thead', null, h('tr', null, ['User', 'E-mail', 'Role', 'Status', 'Connections', 'Last seen', 'Joined', ''].map(x => h('th', null, x)))));
      const body = h('tbody');
      page.items.forEach(u => {
        const self = u.id === me.id;
        body.appendChild(h('tr', null,
          h('td', null, h('div', { class: 'd-flex gap-2 align-items-center' }, avatar({ id: u.id, displayName: u.displayName, online: u.online }, 'sm', { presence: true }),
            h('div', null, h('div', { class: 'fw-600' }, u.displayName), h('div', { class: 'small-2 text-muted-cf' }, '@' + u.username)))),
          h('td', { class: 'small' }, u.email),
          h('td', null, h('span', { class: `role-badge ${u.role === 'ADMIN' ? 'owner' : ''}` }, u.role)),
          h('td', null, u.enabled ? h('span', { class: 'text-success small fw-600' }, 'Active') : h('span', { class: 'text-danger small fw-600' }, 'Disabled')),
          h('td', null, String(u.activeConnections)),
          h('td', { class: 'small' }, u.online ? 'Online' : CF.fmtRelative(u.lastSeenAt)),
          h('td', { class: 'small' }, new Date(u.createdAt).toLocaleDateString()),
          h('td', { class: 'text-end text-nowrap' }, self ? h('span', { class: 'small text-muted-cf' }, 'you') : [
            h('button', { class: `btn btn-sm me-1 ${u.enabled ? 'btn-outline-danger' : 'btn-soft'}`, onclick: () => setEnabled(u, !u.enabled) }, u.enabled ? 'Disable' : 'Enable'),
            h('button', { class: 'btn btn-soft btn-sm', onclick: () => setRole(u, u.role === 'ADMIN' ? 'USER' : 'ADMIN') }, u.role === 'ADMIN' ? 'Make user' : 'Make admin')])));
      });
      t.appendChild(body);
      $('#usersInfo').textContent = `${page.totalElements} users · page ${page.page + 1} of ${Math.max(1, page.totalPages)}`;
      $('#prevUsers').disabled = page.page === 0;
      $('#nextUsers').disabled = !page.hasMore;
    } catch (e) { toast(errorMessage(e), 'error'); }
  }

  async function setEnabled(u, enabled) {
    if (!enabled && !await CF.confirmDialog(`Disable @${u.username}? Their sessions and connections are closed immediately.`, 'Disable')) return;
    try { await api.put(`/api/admin/users/${u.id}/status`, { enabled }); toast('User updated', 'success'); loadUsers(); } catch (e) { toast(errorMessage(e), 'error'); }
  }
  async function setRole(u, role) {
    if (!await CF.confirmDialog(`Change @${u.username}'s role to ${role}?`, 'Change role', false)) return;
    try { await api.put(`/api/admin/users/${u.id}/role`, { role }); toast('Role updated', 'success'); loadUsers(); } catch (e) { toast(errorMessage(e), 'error'); }
  }

  async function loadConnections() {
    try {
      const list = await api.get('/api/admin/connections');
      const t = clear($('#connTable'));
      t.appendChild(h('thead', null, h('tr', null, ['User', 'Session', 'Connected', 'Idle'].map(x => h('th', null, x)))));
      const body = h('tbody');
      if (!list.length) body.appendChild(h('tr', null, h('td', { colspan: '4', class: 'text-muted-cf text-center py-3' }, 'No open connections.')));
      list.slice(0, 100).forEach(c => body.appendChild(h('tr', null,
        h('td', null, '@' + c.username), h('td', { class: 'small font-monospace' }, String(c.sessionId).slice(0, 8)),
        h('td', { class: 'small' }, CF.fmtRelative(c.connectedAt)), h('td', { class: 'small' }, Math.round(c.idleMs / 1000) + ' s'))));
      t.appendChild(body);
    } catch (e) { /* ignore */ }
  }

  $('#reportStatus').addEventListener('change', loadReports);
  $('#userSearch').addEventListener('input', CF.debounce(e => { usersState.q = e.target.value.trim(); usersState.page = 0; loadUsers(); }, 300));
  $('#prevUsers').addEventListener('click', () => { if (usersState.page > 0) { usersState.page--; loadUsers(); } });
  $('#nextUsers').addEventListener('click', () => { usersState.page++; loadUsers(); });
  $('#refreshBtn').addEventListener('click', () => { loadDashboard(); loadReports(); loadUsers(); loadConnections(); });

  await Promise.all([loadDashboard(), loadReports(), loadUsers(), loadConnections()]);
  setInterval(() => { if (document.visibilityState === 'visible') { loadDashboard(); loadConnections(); } }, 10000);
})();
