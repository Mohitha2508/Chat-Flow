/* Own profile (edit, avatar, password) or another user's profile (?id=). */
(async () => {
  'use strict';
  const { api, h, $, icon, clear, avatar, toast, errorMessage } = CF;
  let me = await CF.requireAuth();
  CF.setupNav(me);
  CF.keepSessionAlive();

  const viewId = Number(new URLSearchParams(location.search).get('id')) || me.id;
  const own = viewId === me.id;
  $('#ownSections').classList.toggle('hidden', !own);

  async function renderHero() {
    const u = own ? await api.get('/api/auth/me') : await api.get(`/api/users/${viewId}`);
    if (own) me = u;
    const hero = clear($('#hero'));
    const av = avatar({ ...u, online: own ? true : u.online }, 'xl', { presence: true });
    const avBox = own
      ? h('label', { class: 'avatar-edit', for: 'avatarFile', title: 'Change profile picture' }, av, h('span', { class: 'ae-overlay' }, icon('camera')))
      : av;
    hero.appendChild(avBox);
    hero.appendChild(h('div', { class: 'flex-grow-1 min-w-0' },
      h('h2', { class: 'fw-bold mb-0' }, u.displayName),
      h('div', { class: 'text-muted-cf' }, '@' + u.username, own && u.email ? ' · ' + u.email : ''),
      h('div', { class: 'mt-2 d-flex flex-wrap gap-3 small' },
        h('span', { class: (own || u.online) ? 'text-success fw-600' : 'text-muted-cf' }, icon('circle-fill', 'me-1 small'), (own || u.online) ? 'Online' : 'Offline'),
        h('span', { class: 'text-muted-cf' }, icon('clock-history', 'me-1'), 'Last seen ', own ? 'now' : CF.fmtRelative(u.lastSeenAt)),
        h('span', { class: 'text-muted-cf' }, icon('calendar3', 'me-1'), 'Joined ', new Date(u.joinedAt).toLocaleDateString()),
        own && u.role === 'ADMIN' ? h('span', { class: 'badge badge-soft' }, 'Platform admin') : null),
      u.bio ? h('p', { class: 'mt-3 mb-0' }, u.bio) : null));
    if (!own) {
      hero.appendChild(h('a', { class: 'btn btn-primary', href: `/chat.html?user=${u.id}` }, icon('chat-dots', 'me-1'), 'Send message'));
    } else {
      $('#displayName').value = u.displayName;
      $('#bio').value = u.bio || '';
      $('#bioCount').textContent = String(($('#bio').value || '').length);
    }
  }

  try { await renderHero(); } catch (e) { toast(errorMessage(e), 'error'); }
  if (!own) return;

  $('#bio').addEventListener('input', () => { $('#bioCount').textContent = String($('#bio').value.length); });

  $('#profileForm').addEventListener('submit', async (e) => {
    e.preventDefault();
    const displayName = $('#displayName').value.trim();
    if (!displayName) { toast('Display name is required', 'error'); return; }
    try {
      await api.put('/api/users/me', { displayName, bio: $('#bio').value.trim() || null });
      const file = $('#avatarFile').files[0];
      if (file) { await api.upload('/api/users/me/avatar', file); $('#avatarFile').value = ''; }
      toast('Profile saved', 'success');
      await renderHero();
    } catch (err) { toast(errorMessage(err), 'error'); }
  });

  $('#avatarFile').addEventListener('change', async () => {
    const file = $('#avatarFile').files[0];
    if (!file) return;
    try { await api.upload('/api/users/me/avatar', file); $('#avatarFile').value = ''; toast('Profile picture updated', 'success'); await renderHero(); }
    catch (err) { toast(errorMessage(err), 'error'); }
  });

  $('#passwordForm').addEventListener('submit', async (e) => {
    e.preventDefault();
    const currentPassword = $('#currentPassword').value, newPassword = $('#newPassword').value;
    if (newPassword.length < 8 || !/[A-Za-z]/.test(newPassword) || !/\d/.test(newPassword)) {
      toast('New password needs 8+ characters with a letter and a digit', 'error'); return;
    }
    try {
      await api.put('/api/users/me/password', { currentPassword, newPassword });
      $('#passwordForm').reset();
      toast('Password updated', 'success');
    } catch (err) { toast(errorMessage(err), 'error'); }
  });
})();
