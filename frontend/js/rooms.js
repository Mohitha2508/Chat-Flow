/* Room discovery, creation, join/leave and administration (members, roles, settings, deletion). */
(async () => {
  'use strict';
  const { api, h, $, $$, icon, clear, avatar, toast, errorMessage } = CF;
  const me = await CF.requireAuth();
  CF.setupNav(me);
  CF.keepSessionAlive();

  const state = { scope: 'all', page: 0, q: '', hasMore: false };
  const grid = $('#roomGrid');

  async function load(reset = true) {
    if (reset) { state.page = 0; clear(grid); }
    try {
      let items;
      if (state.scope === 'mine') {
        items = (await api.get('/api/rooms?scope=mine')).filter(r => !state.q || r.name.toLowerCase().includes(state.q.toLowerCase()));
        state.hasMore = false;
      } else {
        const page = await api.get(`/api/rooms?scope=all&size=24&page=${state.page}` + (state.q ? '&q=' + encodeURIComponent(state.q) : ''));
        items = page.items; state.hasMore = page.hasMore;
      }
      if (reset && !items.length) {
        grid.appendChild(h('div', { class: 'col-12' }, h('div', { class: 'card-cf empty-state' }, icon('search'),
          state.scope === 'mine' ? 'You have not joined any rooms yet.' : 'No rooms match your search.')));
      }
      items.forEach(r => grid.appendChild(card(r)));
      $('#moreBtn').classList.toggle('hidden', !state.hasMore);
    } catch (e) { toast(errorMessage(e), 'error'); }
  }

  function card(r) {
    const canManage = r.myRole === 'OWNER' || r.myRole === 'ADMIN';
    return h('div', { class: 'col-sm-6 col-lg-4' },
      h('div', { class: 'card-cf room-card' },
        h('div', { class: 'd-flex gap-3 align-items-center' },
          avatar({ id: 'room' + r.id, name: r.name }, 'lg', { room: true }),
          h('div', { class: 'min-w-0' },
            h('div', { class: 'fw-bold truncate' }, r.name),
            h('div', { class: 'small text-muted-cf' },
              r.visibility === 'PRIVATE' ? [icon('lock-fill', 'me-1'), 'Private'] : [icon('globe2', 'me-1'), 'Public'],
              ` · ${r.memberCount} member${r.memberCount === 1 ? '' : 's'}`))),
        h('div', { class: 'rc-desc' }, r.description || 'No description.'),
        h('div', { class: 'small text-muted-cf' }, 'Owner: ', r.ownerDisplayName, r.myRole ? ` · You: ${r.myRole.toLowerCase()}` : ''),
        h('div', { class: 'd-flex gap-2' },
          r.joined
            ? h('a', { class: 'btn btn-primary btn-sm flex-grow-1', href: `/chat.html?r=${r.id}` }, icon('chat-dots', 'me-1'), 'Open')
            : h('button', { class: 'btn btn-primary btn-sm flex-grow-1', onclick: () => join(r) }, icon('box-arrow-in-right', 'me-1'), 'Join'),
          canManage ? h('button', { class: 'btn btn-soft btn-sm', onclick: () => manage(r.id) }, icon('sliders', 'me-1'), 'Manage') : null,
          r.joined && r.myRole !== 'OWNER' ? h('button', { class: 'btn btn-outline-danger btn-sm', onclick: () => leave(r) }, 'Leave') : null)));
  }

  async function join(r) {
    try { await api.post(`/api/rooms/${r.id}/join`); toast(`Joined ${r.name}`, 'success'); location.href = `/chat.html?r=${r.id}`; }
    catch (e) { toast(errorMessage(e), 'error'); }
  }
  async function leave(r) {
    if (!await CF.confirmDialog(`Leave ${r.name}?`, 'Leave')) return;
    try { await api.post(`/api/rooms/${r.id}/leave`); toast(`Left ${r.name}`); load(); } catch (e) { toast(errorMessage(e), 'error'); }
  }

  $$('[data-scope]').forEach(b => b.addEventListener('click', () => {
    state.scope = b.dataset.scope;
    $$('[data-scope]').forEach(x => x.classList.toggle('active', x === b));
    load();
  }));
  $('#roomSearch').addEventListener('input', CF.debounce(e => { state.q = e.target.value.trim(); load(); }, 300));
  $('#moreBtn').addEventListener('click', () => { state.page++; load(false); });

  // ----------------------------------------------------------- create
  const createModal = new bootstrap.Modal($('#createModal'));
  $('#createBtn').addEventListener('click', () => createModal.show());
  $('#createModal').addEventListener('shown.bs.modal', () => $('#roomName').focus());
  $('#createForm').addEventListener('submit', async (e) => {
    e.preventDefault();
    const err = $('#createError');
    err.classList.add('hidden');
    const name = $('#roomName').value.trim();
    if (name.length < 3) { err.textContent = 'Room name must be at least 3 characters'; err.classList.remove('hidden'); return; }
    try {
      const room = await api.post('/api/rooms', {
        name, description: $('#roomDesc').value.trim() || null,
        visibility: $('#createForm').querySelector('input[name="visibility"]:checked').value,
      });
      createModal.hide();
      location.href = `/chat.html?r=${room.id}`;
    } catch (ex) { err.textContent = errorMessage(ex); err.classList.remove('hidden'); }
  });

  // ----------------------------------------------------------- manage
  const manageModal = new bootstrap.Modal($('#manageModal'));
  async function manage(roomId) {
    const body = clear($('#manageBody'));
    body.appendChild(h('div', { class: 'text-muted-cf' }, 'Loading…'));
    manageModal.show();
    try {
      const [room, members] = await Promise.all([api.get(`/api/rooms/${roomId}`), api.get(`/api/rooms/${roomId}/members`)]);
      renderManage(room, members);
    } catch (e) { clear(body).appendChild(h('div', { class: 'text-danger' }, errorMessage(e))); }
  }

  function renderManage(room, members) {
    const body = clear($('#manageBody'));
    $('#manageTitle').textContent = 'Manage · ' + room.name;
    const isOwner = room.myRole === 'OWNER';

    const desc = h('textarea', { class: 'form-control', rows: '2', maxlength: '500' }); desc.value = room.description || '';
    const vis = h('select', { class: 'form-select' }, h('option', { value: 'PUBLIC' }, 'Public'), h('option', { value: 'PRIVATE' }, 'Private'));
    vis.value = room.visibility;
    body.appendChild(h('div', { class: 'card-cf p-3 mb-3' },
      h('div', { class: 'fw-bold mb-2' }, 'Room settings'),
      h('label', { class: 'form-label small fw-600' }, 'Description'), desc,
      h('div', { class: 'row g-2 mt-1 align-items-end' },
        h('div', { class: 'col' }, h('label', { class: 'form-label small fw-600' }, 'Visibility'), vis),
        h('div', { class: 'col-auto' }, h('button', { class: 'btn btn-primary', onclick: async () => {
          try { await api.put(`/api/rooms/${room.id}`, { description: desc.value, visibility: vis.value }); toast('Room updated', 'success'); load(); }
          catch (e) { toast(errorMessage(e), 'error'); }
        } }, 'Save')))));

    // add member
    const search = h('input', { class: 'form-control', placeholder: 'Search people to add…' });
    const results = h('div', { class: 'mt-2' });
    search.addEventListener('input', CF.debounce(async () => {
      clear(results);
      const q = search.value.trim();
      if (q.length < 2) return;
      const page = await api.get('/api/users/search?size=6&q=' + encodeURIComponent(q));
      const ids = new Set(members.map(m => m.userId));
      page.items.filter(u => !ids.has(u.id)).forEach(u => results.appendChild(h('div', { class: 'member-row' },
        avatar(u, 'sm'), h('div', { class: 'flex-grow-1 min-w-0' }, h('div', { class: 'fw-600 truncate' }, u.displayName), h('div', { class: 'small-2 text-muted-cf' }, '@' + u.username)),
        h('button', { class: 'btn btn-soft btn-sm', onclick: async () => {
          try { await api.post(`/api/rooms/${room.id}/members`, { userId: u.id }); toast(`${u.displayName} added`, 'success'); manage(room.id); }
          catch (e) { toast(errorMessage(e), 'error'); }
        } }, icon('person-plus', 'me-1'), 'Add'))));
    }, 250));
    body.appendChild(h('div', { class: 'card-cf p-3 mb-3' }, h('div', { class: 'fw-bold mb-2' }, 'Add members'), search, results));

    // members table
    const table = h('table', { class: 'table table-cf' },
      h('thead', null, h('tr', null, h('th', null, 'Member'), h('th', null, 'Role'), h('th', { class: 'text-end' }, 'Actions'))),
      h('tbody', null, members.map(m => {
        let roleCell = h('span', { class: `role-badge ${m.role === 'OWNER' ? 'owner' : ''}` }, m.role);
        if (isOwner && m.role !== 'OWNER') {
          const sel = h('select', { class: 'form-select form-select-sm w-auto' },
            h('option', { value: 'MEMBER' }, 'Member'), h('option', { value: 'ADMIN' }, 'Admin'), h('option', { value: 'OWNER' }, 'Owner (transfer)'));
          sel.value = m.role;
          sel.addEventListener('change', async () => {
            if (sel.value === 'OWNER' && !await CF.confirmDialog(`Transfer ownership to ${m.displayName}? You will become an admin.`, 'Transfer')) { sel.value = m.role; return; }
            try { await api.put(`/api/rooms/${room.id}/members/${m.userId}/role`, { role: sel.value }); toast('Role updated', 'success'); manage(room.id); load(); }
            catch (e) { toast(errorMessage(e), 'error'); sel.value = m.role; }
          });
          roleCell = sel;
        }
        const canRemove = m.userId !== me.id && m.role !== 'OWNER' && (isOwner || m.role === 'MEMBER');
        return h('tr', null,
          h('td', null, h('div', { class: 'd-flex gap-2 align-items-center' }, avatar({ id: m.userId, displayName: m.displayName, avatarUrl: m.avatarUrl, online: m.online }, 'sm', { presence: true }),
            h('div', null, h('div', { class: 'fw-600' }, m.displayName), h('div', { class: 'small-2 text-muted-cf' }, '@' + m.username)))),
          h('td', null, roleCell),
          h('td', { class: 'text-end' }, canRemove ? h('button', { class: 'btn btn-outline-danger btn-sm', onclick: async () => {
            if (!await CF.confirmDialog(`Remove ${m.displayName}?`, 'Remove')) return;
            try { await api.del(`/api/rooms/${room.id}/members/${m.userId}`); manage(room.id); load(); } catch (e) { toast(errorMessage(e), 'error'); }
          } }, icon('person-x')) : null));
      })));
    body.appendChild(h('div', { class: 'card-cf p-3 mb-3' }, h('div', { class: 'fw-bold mb-2' }, `Members (${members.length})`), h('div', { class: 'table-responsive' }, table)));

    if (isOwner || me.role === 'ADMIN') {
      body.appendChild(h('div', { class: 'card-cf p-3 border-danger' },
        h('div', { class: 'fw-bold text-danger mb-1' }, 'Danger zone'),
        h('div', { class: 'small text-muted-cf mb-2' }, 'Deleting a room closes it for every member. Its history is kept for audit but hidden.'),
        h('button', { class: 'btn btn-danger btn-sm', onclick: async () => {
          if (!await CF.confirmDialog(`Delete ${room.name} for everyone?`, 'Delete room')) return;
          try { await api.del(`/api/rooms/${room.id}`); manageModal.hide(); toast('Room deleted'); load(); } catch (e) { toast(errorMessage(e), 'error'); }
        } }, icon('trash', 'me-1'), 'Delete room')));
    }
  }

  await load();
  const params = new URLSearchParams(location.search);
  if (params.has('create')) createModal.show();
  if (params.get('manage')) manage(Number(params.get('manage')));
})();
