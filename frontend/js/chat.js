/* =====================================================================
   Chat dashboard: sidebar (conversations, rooms, people search),
   active conversation (history, live messages, receipts, typing, edits),
   details panel (profile / room members / shared media / active users).
   ===================================================================== */
(async () => {
  'use strict';
  const { api, h, $, $$, icon, clear, avatar, toast, errorMessage } = CF;

  const me = await CF.requireAuth();
  CF.setupNav(me);
  CF.keepSessionAlive();

  const socket = new ChatSocket();
  const state = {
    tab: 'chats',
    conversations: new Map(),   // id -> ConversationDto
    rooms: new Map(),           // id -> RoomDto (rooms I belong to)
    online: new Set(),
    active: null,               // { kind: 'conversation' | 'room', id }
    list: [],                   // messages of the active chat, oldest -> newest
    byId: new Map(),            // messageId -> message
    pending: new Map(),         // clientMessageId -> message (optimistic)
    cursor: null, hasMore: false, loadingOlder: false,
    replyTo: null, editing: null,
    typing: new Map(),          // userId -> { name, timer }
    members: [], myRole: null,
    lastReadSent: 0,
    searchResults: null,
    wasDisconnected: false,
  };

  // ------------------------------------------------------------------ elements
  const el = {
    shell: $('#shell'), list: $('#sidebarList'), search: $('#sidebarSearch'),
    welcome: $('#welcome'), view: $('#chatView'), messages: $('#messages'), typing: $('#typing'),
    title: $('#chatTitle'), sub: $('#chatSub'), chatAvatar: $('#chatAvatar'),
    input: $('#messageInput'), composer: $('#composer'), fileInput: $('#fileInput'),
    ctx: $('#composerContext'), ctxIcon: $('#ccIcon'), ctxTitle: $('#ccTitle'), ctxText: $('#ccText'),
    details: $('#detailsBody'), connState: $('#connState'), banner: $('#connBanner'),
  };

  // ================================================================== sidebar
  async function loadSidebar() {
    const [convs, rooms] = await Promise.all([
      api.get('/api/conversations'),
      api.get('/api/rooms?scope=mine'),
    ]);
    state.conversations = new Map(convs.map(c => [c.id, c]));
    state.rooms = new Map(rooms.map(r => [r.id, r]));
    convs.forEach(c => { if (c.otherUser.online) state.online.add(c.otherUser.id); });
    renderSidebar();
  }
  const reloadSidebar = CF.debounce(() => loadSidebar().catch(() => {}), 300);

  function previewText(m) {
    if (!m) return 'No messages yet';
    if (m.deleted) return 'Message deleted';
    const who = m.senderId === me.id ? 'You: ' : (m.roomId ? m.senderDisplayName.split(' ')[0] + ': ' : '');
    const body = m.content || (m.attachment ? (m.attachment.kind === 'IMAGE' ? '📷 Photo' : '📎 ' + m.attachment.filename) : '');
    return who + body;
  }

  function renderSidebar() {
    const q = el.search.value.trim().toLowerCase();
    clear(el.list);
    const totalConvUnread = [...state.conversations.values()].reduce((a, c) => a + c.unreadCount, 0);
    const totalRoomUnread = [...state.rooms.values()].reduce((a, r) => a + r.unreadCount, 0);
    setBadge($('#chatsBadge'), totalConvUnread);
    setBadge($('#roomsBadge'), totalRoomUnread);

    if (state.tab === 'chats') {
      const convs = [...state.conversations.values()]
        .filter(c => !q || c.otherUser.displayName.toLowerCase().includes(q) || c.otherUser.username.toLowerCase().includes(q))
        .sort((a, b) => (b.lastMessageAt || b.createdAt || '').localeCompare(a.lastMessageAt || a.createdAt || ''));
      if (convs.length) el.list.appendChild(h('div', { class: 'list-section-title' }, 'Direct messages'));
      convs.forEach(c => el.list.appendChild(conversationItem(c)));
      if (q.length >= 1) searchPeople(q);
      else if (!convs.length) el.list.appendChild(h('div', { class: 'empty-state' }, icon('chat-square-heart'),
        'No conversations yet.', h('br'), 'Search for a person above to start chatting.'));
    } else {
      const rooms = [...state.rooms.values()]
        .filter(r => !q || r.name.toLowerCase().includes(q))
        .sort((a, b) => (b.lastMessageAt || b.createdAt || '').localeCompare(a.lastMessageAt || a.createdAt || ''));
      if (rooms.length) el.list.appendChild(h('div', { class: 'list-section-title' }, 'Your rooms'));
      rooms.forEach(r => el.list.appendChild(roomItem(r)));
      if (!rooms.length) el.list.appendChild(h('div', { class: 'empty-state' }, icon('people'),
        'You have not joined any rooms.', h('br'), h('a', { href: '/rooms.html' }, 'Browse public rooms')));
    }
  }

  function setBadge(b, n) { b.textContent = n > 99 ? '99+' : String(n); b.classList.toggle('hidden', !n); }

  function conversationItem(c) {
    const u = { ...c.otherUser, online: state.online.has(c.otherUser.id) };
    const active = state.active && state.active.kind === 'conversation' && state.active.id === c.id;
    return h('button', { class: `chat-item ${active ? 'active' : ''} ${c.unreadCount ? 'unread' : ''}`, onclick: () => openChat('conversation', c.id) },
      avatar(u, '', { presence: true }),
      h('div', { class: 'min-w-0 flex-grow-1' },
        h('div', { class: 'd-flex justify-content-between gap-2' },
          h('span', { class: 'ci-name truncate' }, u.displayName),
          h('span', { class: 'ci-time' }, CF.fmtShort(c.lastMessage ? c.lastMessage.timestamp : c.createdAt))),
        h('div', { class: 'd-flex justify-content-between gap-2 align-items-center' },
          h('span', { class: 'ci-preview truncate' }, previewText(c.lastMessage)),
          c.unreadCount ? h('span', { class: 'badge-unread' }, String(c.unreadCount)) : null)));
  }

  function roomItem(r) {
    const active = state.active && state.active.kind === 'room' && state.active.id === r.id;
    return h('button', { class: `chat-item ${active ? 'active' : ''} ${r.unreadCount ? 'unread' : ''}`, onclick: () => openChat('room', r.id) },
      avatar({ id: 'room' + r.id, name: r.name }, '', { room: true }),
      h('div', { class: 'min-w-0 flex-grow-1' },
        h('div', { class: 'd-flex justify-content-between gap-2' },
          h('span', { class: 'ci-name truncate' }, r.visibility === 'PRIVATE' ? icon('lock-fill', 'me-1 small') : null, r.name),
          h('span', { class: 'ci-time' }, CF.fmtShort(r.lastMessage ? r.lastMessage.timestamp : r.createdAt))),
        h('div', { class: 'd-flex justify-content-between gap-2 align-items-center' },
          h('span', { class: 'ci-preview truncate' }, previewText(r.lastMessage)),
          r.unreadCount ? h('span', { class: 'badge-unread' }, String(r.unreadCount)) : null)));
  }

  const searchPeople = CF.debounce(async (q) => {
    if (el.search.value.trim().toLowerCase() !== q) return;
    try {
      const page = await api.get('/api/users/search?size=10&q=' + encodeURIComponent(q));
      const known = new Set([...state.conversations.values()].map(c => c.otherUser.id));
      const people = page.items.filter(u => !known.has(u.id));
      if (!people.length) return;
      el.list.appendChild(h('div', { class: 'list-section-title' }, 'People'));
      people.forEach(u => el.list.appendChild(h('button', { class: 'chat-item', onclick: () => startConversation(u.id) },
        avatar(u, '', { presence: true }),
        h('div', { class: 'min-w-0 flex-grow-1' },
          h('div', { class: 'ci-name truncate' }, u.displayName),
          h('div', { class: 'ci-preview truncate' }, '@' + u.username + ' · ' + CF.presenceText(u))),
        icon('chat-dots', 'text-muted-cf'))));
    } catch (e) { /* ignore */ }
  }, 250);

  async function startConversation(userId) {
    try {
      const c = await api.post('/api/conversations', { userId });
      state.conversations.set(c.id, c);
      el.search.value = '';
      state.tab = 'chats';
      syncTabs();
      renderSidebar();
      openChat('conversation', c.id);
    } catch (e) { toast(errorMessage(e), 'error'); }
  }

  function syncTabs() { $$('[data-tab]').forEach(b => b.classList.toggle('active', b.dataset.tab === state.tab)); }
  $$('[data-tab]').forEach(b => b.addEventListener('click', () => { state.tab = b.dataset.tab; syncTabs(); renderSidebar(); }));
  el.search.addEventListener('input', () => renderSidebar());

  // ================================================================== open chat
  function activeDto() {
    if (!state.active) return null;
    return state.active.kind === 'conversation' ? state.conversations.get(state.active.id) : state.rooms.get(state.active.id);
  }

  async function openChat(kind, id, opts = {}) {
    if (state.active && state.active.kind === kind && state.active.id === id && !opts.force) {
      el.shell.classList.add('chat-open');
      return;
    }
    stopTyping();
    state.active = { kind, id };
    state.list = []; state.byId = new Map(); state.pending = new Map();
    state.cursor = null; state.hasMore = false; state.lastReadSent = 0;
    state.typing.forEach(t => clearTimeout(t.timer)); state.typing.clear();
    cancelContext();
    el.welcome.classList.add('hidden');
    el.view.classList.remove('hidden');
    el.shell.classList.add('chat-open');
    renderHeader();
    renderTyping();
    renderSidebar();
    clear(el.messages).appendChild(h('div', { class: 'sys-note' }, h('span', { class: 'spinner-border spinner-border-sm me-2' }), 'Loading messages…'));
    try {
      const url = kind === 'conversation' ? `/api/conversations/${id}/messages?size=50` : `/api/rooms/${id}/messages?size=50`;
      const page = await api.get(url);
      if (!isActive(kind, id)) return;
      state.list = page.items.slice().reverse();
      state.list.forEach(m => state.byId.set(m.messageId, m));
      state.cursor = page.nextCursor; state.hasMore = page.hasMore;
      renderAll(true);
      ackHistory(page.items);
      markRead();
      if (kind === 'room') await loadMembers();
      renderDetails();
      if (opts.focusMessageId) locateMessage(opts.focusMessageId);
      el.input.focus();
    } catch (e) {
      clear(el.messages).appendChild(h('div', { class: 'empty-state' }, icon('exclamation-circle'), errorMessage(e)));
    }
    try { history.replaceState(null, '', `/chat.html?${kind === 'conversation' ? 'c' : 'r'}=${id}`); } catch (e) { /* */ }
  }

  function isActive(kind, id) { return state.active && state.active.kind === kind && state.active.id === id; }

  function renderHeader() {
    const dto = activeDto();
    clear(el.chatAvatar);
    if (!dto) return;
    if (state.active.kind === 'conversation') {
      const u = { ...dto.otherUser, online: state.online.has(dto.otherUser.id) };
      el.chatAvatar.appendChild(avatar(u, '', { presence: true }));
      el.title.textContent = u.displayName;
      el.sub.textContent = CF.presenceText(u);
    } else {
      el.chatAvatar.appendChild(avatar({ id: 'room' + dto.id, name: dto.name }, '', { room: true }));
      el.title.textContent = dto.name;
      const onlineCount = state.members.filter(m => state.online.has(m.userId)).length;
      el.sub.textContent = `${dto.memberCount} member${dto.memberCount === 1 ? '' : 's'}` + (state.members.length ? ` · ${onlineCount} online` : '');
    }
  }

  $('#backBtn').addEventListener('click', () => el.shell.classList.remove('chat-open'));
  $('#detailsBtn').addEventListener('click', () => { el.shell.classList.toggle('details-hidden'); renderDetails(); });
  $('#closeDetails').addEventListener('click', () => el.shell.classList.add('details-hidden'));

  // ================================================================== messages rendering
  const GROUP_MS = 5 * 60 * 1000;

  function renderAll(scrollToBottom) {
    const prevHeight = el.messages.scrollHeight;
    const prevTop = el.messages.scrollTop;
    clear(el.messages);
    if (state.hasMore) {
      el.messages.appendChild(h('button', { class: 'btn btn-sm btn-soft load-older', onclick: loadOlder }, icon('arrow-up', 'me-1'), 'Load older messages'));
    }
    if (!state.list.length) {
      el.messages.appendChild(h('div', { class: 'empty-state my-auto' }, icon('chat-heart'), 'No messages yet. Say hello! 👋'));
    }
    let prev = null;
    for (const m of state.list) {
      if (!prev || new Date(prev.timestamp).toDateString() !== new Date(m.timestamp).toDateString()) {
        el.messages.appendChild(h('div', { class: 'day-sep' }, CF.fmtDay(m.timestamp)));
        prev = null;
      }
      el.messages.appendChild(messageRow(m, isGrouped(prev, m)));
      prev = m;
    }
    if (scrollToBottom) el.messages.scrollTop = el.messages.scrollHeight;
    else el.messages.scrollTop = prevTop + (el.messages.scrollHeight - prevHeight);
  }

  function isGrouped(prev, m) {
    return !!prev && prev.senderId === m.senderId && !prev.system &&
      new Date(m.timestamp) - new Date(prev.timestamp) < GROUP_MS;
  }

  function appendMessage(m) {
    const atBottom = el.messages.scrollHeight - el.messages.scrollTop - el.messages.clientHeight < 120;
    const last = state.list[state.list.length - 1];
    state.list.push(m);
    if (m.messageId) state.byId.set(m.messageId, m);
    const empty = el.messages.querySelector('.empty-state');
    if (empty) empty.remove();
    if (!last || new Date(last.timestamp).toDateString() !== new Date(m.timestamp).toDateString()) {
      el.messages.appendChild(h('div', { class: 'day-sep' }, CF.fmtDay(m.timestamp)));
      el.messages.appendChild(messageRow(m, false));
    } else {
      el.messages.appendChild(messageRow(m, isGrouped(last, m)));
    }
    if (atBottom || m.senderId === me.id) el.messages.scrollTop = el.messages.scrollHeight;
  }

  function replaceRow(m) {
    const key = m.messageId ? `[data-mid="${m.messageId}"]` : `[data-cid="${CSS.escape(m.clientMessageId)}"]`;
    const old = el.messages.querySelector(key);
    if (!old) return;
    old.replaceWith(messageRow(m, old.classList.contains('grouped')));
  }

  function statusTick(m) {
    if (m.senderId !== me.id || m.deleted) return null;
    const s = m.localStatus || m.status;
    if (s === 'PENDING') return h('i', { class: 'bi bi-clock tick', title: 'Sending…' });
    if (s === 'FAILED') return h('i', { class: 'bi bi-exclamation-circle tick text-warning', title: 'Not sent' });
    if (s === 'READ') return h('i', { class: 'bi bi-check2-all tick read', title: 'Read' });
    if (s === 'DELIVERED') return h('i', { class: 'bi bi-check2-all tick', title: 'Delivered' });
    return h('i', { class: 'bi bi-check2 tick', title: 'Sent' });
  }

  function attachmentView(a) {
    if (!a) return null;
    if (a.kind === 'IMAGE' && a.previewUrl) {
      return h('img', { class: 'attach-img', src: a.previewUrl, alt: a.filename, loading: 'lazy', onclick: () => CF.lightbox(a.previewUrl) });
    }
    const ic = a.kind === 'PDF' ? 'file-earmark-pdf-fill' : /word/.test(a.mimeType) ? 'file-earmark-word-fill'
      : /sheet|excel|csv/.test(a.mimeType) ? 'file-earmark-spreadsheet-fill' : /presentation|powerpoint/.test(a.mimeType) ? 'file-earmark-slides-fill'
      : /zip/.test(a.mimeType) ? 'file-earmark-zip-fill' : 'file-earmark-text-fill';
    return h('a', { class: 'attach-file', href: a.downloadUrl, download: a.filename },
      icon(ic), h('div', { class: 'min-w-0' }, h('div', { class: 'fw-600 truncate' }, a.filename), h('div', { class: 'small-2 opacity-75' }, CF.fmtBytes(a.size))),
      icon('download', 'ms-auto'));
  }

  function canModerate() { return state.active && state.active.kind === 'room' && (state.myRole === 'OWNER' || state.myRole === 'ADMIN'); }

  function messageRow(m, grouped) {
    if (m.system) return h('div', { class: 'sys-note' }, m.content);
    const own = m.senderId === me.id;
    const showName = state.active.kind === 'room' && !own && !grouped;
    const bubbleCls = ['bubble'];
    if (m.deleted) bubbleCls.push('deleted');
    if ((m.localStatus) === 'PENDING') bubbleCls.push('pending');
    if ((m.localStatus) === 'FAILED') bubbleCls.push('failed');

    const bubble = h('div', { class: bubbleCls.join(' ') },
      showName ? h('span', { class: 'sender' }, m.senderDisplayName) : null,
      !m.deleted && m.replyTo ? h('div', { class: 'reply-quote', role: 'button', onclick: () => locateMessage(m.replyTo.messageId) },
        h('span', { class: 'rq-name' }, m.replyTo.senderDisplayName), m.replyTo.deleted ? h('em', null, 'Message deleted') : (m.replyTo.snippet || '')) : null,
      m.deleted ? h('span', null, icon('slash-circle', 'me-1'), 'This message was deleted') : null,
      !m.deleted ? attachmentView(m.attachment) : null,
      !m.deleted && m.content ? h('span', { class: 'content' }, m.content) : null,
      h('div', { class: 'meta' }, m.edited && !m.deleted ? h('span', null, 'edited') : null, h('span', null, CF.fmtTime(m.timestamp)), statusTick(m)));

    const actions = [];
    if (!m.deleted && m.messageId) {
      actions.push(actionBtn('reply', 'Reply', () => startReply(m)));
      if (m.content) actions.push(actionBtn('clipboard', 'Copy', () => navigator.clipboard && navigator.clipboard.writeText(m.content).then(() => toast('Copied'))));
      if (own && m.content) actions.push(actionBtn('pencil', 'Edit', () => startEdit(m)));
      if (own) actions.push(actionBtn('info-circle', 'Message info', () => showReceipts(m)));
      if (own || canModerate() || me.role === 'ADMIN') actions.push(actionBtn('trash', 'Delete', () => deleteMessage(m)));
      if (!own) actions.push(actionBtn('flag', 'Report', () => reportMessage(m)));
    }
    if (m.localStatus === 'FAILED') actions.push(actionBtn('arrow-clockwise', 'Retry', () => retrySend(m)));

    const row = h('div', { class: `msg-row ${own ? 'own' : ''} ${grouped ? 'grouped' : ''}` },
      !own ? avatar({ id: m.senderId, displayName: m.senderDisplayName, avatarUrl: m.senderAvatarUrl }, 'sm') : null,
      h('div', { class: 'bubble-wrap' }, bubble, actions.length ? h('div', { class: 'msg-actions' }, actions) : null));
    if (m.messageId) row.dataset.mid = m.messageId;
    if (m.clientMessageId) row.dataset.cid = m.clientMessageId;
    return row;
  }

  function actionBtn(ic, label, fn) {
    return h('button', { type: 'button', title: label, 'aria-label': label, onclick: (e) => { e.stopPropagation(); fn(); } }, icon(ic));
  }

  async function loadOlder() {
    if (!state.hasMore || state.loadingOlder || !state.active) return;
    state.loadingOlder = true;
    const { kind, id } = state.active;
    try {
      const base = kind === 'conversation' ? `/api/conversations/${id}/messages` : `/api/rooms/${id}/messages`;
      const page = await api.get(`${base}?size=50&before=${state.cursor}`);
      if (!isActive(kind, id)) return;
      const older = page.items.slice().reverse().filter(m => !state.byId.has(m.messageId));
      older.forEach(m => state.byId.set(m.messageId, m));
      state.list = older.concat(state.list);
      state.cursor = page.nextCursor; state.hasMore = page.hasMore;
      renderAll(false);
    } catch (e) { toast(errorMessage(e), 'error'); }
    finally { state.loadingOlder = false; }
  }
  el.messages.addEventListener('scroll', () => { if (el.messages.scrollTop < 40) loadOlder(); });

  async function locateMessage(messageId) {
    for (let i = 0; i < 10 && !state.byId.has(messageId) && state.hasMore; i++) await loadOlder();
    const row = el.messages.querySelector(`[data-mid="${messageId}"]`);
    if (!row) { toast('That message is not available any more'); return; }
    row.scrollIntoView({ block: 'center', behavior: 'smooth' });
    const b = row.querySelector('.bubble');
    b.classList.remove('highlight'); void b.offsetWidth; b.classList.add('highlight');
  }

  function systemNote(text) {
    if (!state.active) return;
    appendMessage({ system: true, content: text, timestamp: new Date().toISOString(), senderId: -1 });
  }

  // ================================================================== sending
  el.input.addEventListener('keydown', (e) => {
    if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) { e.preventDefault(); el.composer.requestSubmit(); }
    if (e.key === 'Escape') cancelContext();
  });
  el.input.addEventListener('input', () => {
    el.input.style.height = 'auto';
    el.input.style.height = Math.min(el.input.scrollHeight, 160) + 'px';
    onTyping();
  });

  el.composer.addEventListener('submit', async (e) => {
    e.preventDefault();
    if (!state.active) return;
    const text = el.input.value.trim();
    if (state.editing) {
      const target = state.editing;
      if (!text) return;
      try {
        const updated = await api.put(`/api/messages/${target.messageId}`, { content: text });
        applyUpdate(updated);
        cancelContext();
        el.input.value = '';
      } catch (err) { toast(errorMessage(err), 'error'); }
      return;
    }
    if (!text) return;
    sendMessage(text, null);
    el.input.value = '';
    el.input.style.height = 'auto';
  });

  function sendMessage(text, attachment) {
    const { kind, id } = state.active;
    const clientMessageId = CF.uuid();
    const frame = { type: 'CHAT_MESSAGE', clientMessageId, content: text || null };
    if (kind === 'conversation') frame.conversationId = id; else frame.roomId = id;
    if (state.replyTo) frame.replyToId = state.replyTo.messageId;
    if (attachment) frame.attachmentId = attachment.id;

    const optimistic = {
      messageId: null, clientMessageId, senderId: me.id, senderDisplayName: me.displayName, senderAvatarUrl: me.avatarUrl,
      content: text || null, timestamp: new Date().toISOString(), status: 'SENT', localStatus: 'PENDING',
      conversationId: kind === 'conversation' ? id : null, roomId: kind === 'room' ? id : null,
      replyTo: state.replyTo ? { messageId: state.replyTo.messageId, senderDisplayName: state.replyTo.senderDisplayName, snippet: (state.replyTo.content || '').slice(0, 120) } : null,
      attachment: attachment || null, edited: false, deleted: false,
    };
    state.pending.set(clientMessageId, { optimistic, frame });
    appendMessage(optimistic);
    cancelContext();
    stopTyping();
    socket.sendChat(frame);
    // If no ACK arrives in 15 s while connected, flag it (the outbox still retries on reconnect).
    setTimeout(() => {
      const p = state.pending.get(clientMessageId);
      if (p && p.optimistic.localStatus === 'PENDING' && socket.isOpen()) {
        p.optimistic.localStatus = 'FAILED';
        replaceRow(p.optimistic);
      }
    }, 15000);
  }

  function retrySend(m) {
    const p = state.pending.get(m.clientMessageId);
    if (!p) return;
    p.optimistic.localStatus = 'PENDING';
    replaceRow(p.optimistic);
    socket.sendChat(p.frame);
  }

  // attachments
  $('#attachBtn').addEventListener('click', () => el.fileInput.click());
  el.fileInput.addEventListener('change', async () => {
    const file = el.fileInput.files[0];
    el.fileInput.value = '';
    if (!file || !state.active) return;
    if (file.size > 10 * 1024 * 1024) { toast('Files must be 10 MB or smaller', 'error'); return; }
    showContext('cloud-arrow-up', 'Uploading…', file.name);
    try {
      const att = await api.upload('/api/attachments/upload', file);
      hideContext();
      sendMessage(el.input.value.trim(), att);
      el.input.value = '';
    } catch (e) {
      hideContext();
      toast(errorMessage(e), 'error');
    }
  });

  // reply / edit context bar
  function showContext(ic, title, text) {
    el.ctxIcon.className = 'bi bi-' + ic + ' fs-5 text-primary';
    el.ctxTitle.textContent = title;
    el.ctxText.textContent = text || '';
    el.ctx.classList.remove('hidden');
  }
  function hideContext() { el.ctx.classList.add('hidden'); }
  function cancelContext() {
    if (state.editing) el.input.value = '';
    state.replyTo = null; state.editing = null; hideContext();
  }
  $('#ccClose').addEventListener('click', cancelContext);

  function startReply(m) {
    state.editing = null;
    state.replyTo = m;
    showContext('reply-fill', 'Replying to ' + (m.senderId === me.id ? 'yourself' : m.senderDisplayName),
      m.content || (m.attachment ? m.attachment.filename : ''));
    el.input.focus();
  }
  function startEdit(m) {
    state.replyTo = null;
    state.editing = m;
    showContext('pencil-fill', 'Editing message', m.content);
    el.input.value = m.content;
    el.input.focus();
  }

  async function deleteMessage(m) {
    const own = m.senderId === me.id;
    if (!await CF.confirmDialog(own ? 'Delete this message for everyone?' : 'Delete this message as a moderator?', 'Delete')) return;
    try { applyUpdate(await api.del(`/api/messages/${m.messageId}`)); } catch (e) { toast(errorMessage(e), 'error'); }
  }

  async function reportMessage(m) {
    const reason = await CF.promptDialog('Report message', 'Why are you reporting this message?');
    if (!reason || !reason.trim()) return;
    try { await api.post(`/api/messages/${m.messageId}/report`, { reason: reason.trim() }); toast('Report sent to moderators', 'success'); }
    catch (e) { toast(errorMessage(e), 'error'); }
  }

  async function showReceipts(m) {
    try {
      const receipts = await api.get(`/api/messages/${m.messageId}/receipts`);
      const body = receipts.length ? receipts.map(r => h('div', { class: 'member-row' },
        avatar({ id: r.userId, displayName: r.displayName }, 'sm'),
        h('div', { class: 'flex-grow-1 min-w-0' }, h('div', { class: 'fw-600 truncate' }, r.displayName),
          h('div', { class: 'small-2 text-muted-cf' },
            r.readAt ? 'Read ' + CF.fmtRelative(r.readAt) : 'Delivered ' + CF.fmtRelative(r.deliveredAt))),
        r.status === 'READ' ? h('i', { class: 'bi bi-check2-all text-info' }) : h('i', { class: 'bi bi-check2-all' })))
        : [h('p', { class: 'text-muted-cf mb-0' }, 'Not delivered to anyone yet.')];
      const modalEl = h('div', { class: 'modal fade', tabindex: '-1' },
        h('div', { class: 'modal-dialog modal-dialog-centered' }, h('div', { class: 'modal-content' },
          h('div', { class: 'modal-header border-0' }, h('h5', { class: 'modal-title fw-bold' }, 'Message info'),
            h('button', { class: 'btn-close', 'data-bs-dismiss': 'modal', 'aria-label': 'Close' })),
          h('div', { class: 'modal-body pt-0' },
            h('div', { class: 'small text-muted-cf mb-2' }, 'Sent ' + new Date(m.timestamp).toLocaleString()), body))));
      document.body.appendChild(modalEl);
      const modal = new bootstrap.Modal(modalEl);
      modalEl.addEventListener('hidden.bs.modal', () => modalEl.remove());
      modal.show();
    } catch (e) { toast(errorMessage(e), 'error'); }
  }

  // ================================================================== typing
  let typingActive = false, lastTypingSent = 0, typingStopTimer = null;
  function typingTarget() {
    if (!state.active) return null;
    return state.active.kind === 'conversation' ? { conversationId: state.active.id } : { roomId: state.active.id };
  }
  function onTyping() {
    if (state.editing || !state.active) return;
    const now = Date.now();
    if (!typingActive || now - lastTypingSent > 2500) {
      socket.send({ type: 'TYPING_START', ...typingTarget() });
      lastTypingSent = now; typingActive = true;
    }
    clearTimeout(typingStopTimer);
    typingStopTimer = setTimeout(stopTyping, 3000);
  }
  function stopTyping() {
    clearTimeout(typingStopTimer);
    if (typingActive && state.active) socket.send({ type: 'TYPING_STOP', ...typingTarget() });
    typingActive = false;
  }
  function renderTyping() {
    clear(el.typing);
    const names = [...state.typing.values()].map(t => t.name);
    if (!names.length) return;
    const text = names.length === 1 ? `${names[0]} is typing…` : names.length === 2 ? `${names[0]} and ${names[1]} are typing…` : 'Several people are typing…';
    el.typing.appendChild(h('span', { class: 'typing-dots' }, h('span'), h('span'), h('span')));
    el.typing.appendChild(document.createTextNode(text));
  }

  // ================================================================== receipts (client side)
  function ackHistory(items) {
    // Acknowledge delivery of messages from others that are still marked SENT (offline delivery).
    items.filter(m => m.senderId !== me.id && !m.deleted && m.status === 'SENT').slice(0, 100)
      .forEach(m => socket.ackDelivered(m.messageId));
  }

  function markRead() {
    if (!state.active || document.visibilityState !== 'visible') return;
    const lastOther = [...state.list].reverse().find(m => m.messageId && m.senderId !== me.id);
    const dto = activeDto();
    if (dto) { dto.unreadCount = 0; renderSidebar(); }
    if (!lastOther || lastOther.messageId <= state.lastReadSent) return;
    state.lastReadSent = lastOther.messageId;
    if (!socket.send({ type: 'MESSAGE_READ', messageId: lastOther.messageId })) {
      api.post(`/api/messages/${lastOther.messageId}/read`).catch(() => {});
    }
  }
  document.addEventListener('visibilitychange', markRead);
  window.addEventListener('focus', markRead);

  // ================================================================== socket events
  function upsertPreview(m) {
    if (m.conversationId) {
      const c = state.conversations.get(m.conversationId);
      if (!c) { reloadSidebar(); return; }
      if (!c.lastMessage || c.lastMessage.messageId <= m.messageId) { c.lastMessage = m; c.lastMessageAt = m.timestamp; }
    } else if (m.roomId) {
      const r = state.rooms.get(m.roomId);
      if (!r) { reloadSidebar(); return; }
      if (!r.lastMessage || r.lastMessage.messageId <= m.messageId) { r.lastMessage = m; r.lastMessageAt = m.timestamp; }
    }
  }

  function messageIsForActive(m) {
    return state.active && ((state.active.kind === 'conversation' && m.conversationId === state.active.id) ||
      (state.active.kind === 'room' && m.roomId === state.active.id));
  }

  function onIncomingMessage(m) {
    const own = m.senderId === me.id;
    if (!own) socket.ackDelivered(m.messageId);
    upsertPreview(m);
    if (messageIsForActive(m)) {
      if (state.byId.has(m.messageId)) return;
      const p = m.clientMessageId && state.pending.get(m.clientMessageId);
      if (p) { reconcilePending(m); }
      else appendMessage(m);
      if (!own) {
        state.typing.delete(m.senderId); renderTyping();
        if (document.visibilityState === 'visible') markRead();
        else bumpUnread(m);
      }
    } else if (!own) {
      bumpUnread(m);
    }
    renderSidebar();
  }

  function bumpUnread(m) {
    const dto = m.conversationId ? state.conversations.get(m.conversationId) : state.rooms.get(m.roomId);
    if (dto) dto.unreadCount = (dto.unreadCount || 0) + 1;
  }

  function reconcilePending(serverMsg) {
    const p = state.pending.get(serverMsg.clientMessageId);
    if (!p) return;
    state.pending.delete(serverMsg.clientMessageId);
    const idx = state.list.indexOf(p.optimistic);
    if (idx >= 0) state.list[idx] = serverMsg;
    state.byId.set(serverMsg.messageId, serverMsg);
    const row = el.messages.querySelector(`[data-cid="${CSS.escape(serverMsg.clientMessageId)}"]`);
    if (row) row.replaceWith(messageRow(serverMsg, row.classList.contains('grouped')));
  }

  function applyUpdate(m) {
    upsertPreview(m);
    if (messageIsForActive(m) && state.byId.has(m.messageId)) {
      const existing = state.byId.get(m.messageId);
      const merged = { ...existing, ...m };
      state.byId.set(m.messageId, merged);
      const idx = state.list.findIndex(x => x.messageId === m.messageId);
      if (idx >= 0) state.list[idx] = merged;
      replaceRow(merged);
    }
    renderSidebar();
  }

  const STATUS_ORDER = { SENT: 0, DELIVERED: 1, READ: 2 };
  function onReceipt(e) {
    if (e.userId === me.id && e.type === 'MESSAGE_READ') {
      // I read this on another device: clear the unread badge here too.
      const dto = e.conversationId ? state.conversations.get(e.conversationId) : state.rooms.get(e.roomId);
      if (dto && dto.unreadCount) { dto.unreadCount = 0; renderSidebar(); }
      return;
    }
    const m = state.byId.get(e.messageId);
    if (m && m.senderId === me.id && STATUS_ORDER[e.status] > STATUS_ORDER[m.status]) {
      m.status = e.status;
      replaceRow(m);
    }
  }

  socket.on('CONNECTED', (e) => {
    state.online = new Set(e.onlineUserIds);
    refreshPresence();
    if (state.wasDisconnected) {
      state.wasDisconnected = false;
      loadSidebar().catch(() => {});
      if (state.active) resyncActive();
    }
  });
  socket.on('CHAT_MESSAGE', onIncomingMessage);
  socket.on('MESSAGE_ACK', (e) => {
    const p = state.pending.get(e.clientMessageId);
    if (p && e.message) {
      if (state.byId.has(e.messageId)) { // the broadcast copy arrived first
        state.pending.delete(e.clientMessageId);
        const row = el.messages.querySelector(`[data-cid="${CSS.escape(e.clientMessageId)}"]:not([data-mid])`);
        if (row) row.remove();
        state.list = state.list.filter(x => x !== p.optimistic);
      } else {
        reconcilePending(e.message);
      }
      upsertPreview(e.message);
      renderSidebar();
    }
  });
  socket.on('MESSAGE_EDITED', applyUpdate);
  socket.on('MESSAGE_DELETED', applyUpdate);
  socket.on('MESSAGE_DELIVERED', onReceipt);
  socket.on('MESSAGE_READ', onReceipt);
  socket.on('TYPING_START', (e) => {
    if (!typingForActive(e) || e.userId === me.id) return;
    const prev = state.typing.get(e.userId);
    if (prev) clearTimeout(prev.timer);
    state.typing.set(e.userId, { name: e.displayName, timer: setTimeout(() => { state.typing.delete(e.userId); renderTyping(); }, 5000) });
    renderTyping();
  });
  socket.on('TYPING_STOP', (e) => {
    const prev = state.typing.get(e.userId);
    if (prev) { clearTimeout(prev.timer); state.typing.delete(e.userId); renderTyping(); }
  });
  socket.on('USER_ONLINE', (e) => { state.online.add(e.userId); refreshPresence(); });
  socket.on('USER_OFFLINE', (e) => {
    state.online.delete(e.userId);
    state.conversations.forEach(c => { if (c.otherUser.id === e.userId) c.otherUser.lastSeenAt = e.lastSeenAt; });
    refreshPresence();
  });
  socket.on('JOIN_ROOM', async (e) => {
    if (e.userId === me.id) { reloadSidebar(); return; }
    if (state.active && state.active.kind === 'room' && state.active.id === e.roomId) {
      systemNote(`${e.displayName} ${e.action === 'ADDED' ? 'was added' : 'joined'}`);
      await loadMembers(); renderDetails();
    }
    const r = state.rooms.get(e.roomId); if (r) { r.memberCount++; if (isActive('room', e.roomId)) renderHeader(); }
  });
  socket.on('LEAVE_ROOM', async (e) => {
    if (e.userId === me.id) {
      state.rooms.delete(e.roomId);
      if (isActive('room', e.roomId)) {
        closeChat();
        toast(e.action === 'REMOVED' ? `You were removed from ${e.roomName}` : `You left ${e.roomName}`);
      }
      renderSidebar();
      return;
    }
    const r = state.rooms.get(e.roomId); if (r) r.memberCount = Math.max(0, r.memberCount - 1);
    if (isActive('room', e.roomId)) {
      systemNote(`${e.displayName} ${e.action === 'REMOVED' ? 'was removed' : 'left'}`);
      await loadMembers(); renderHeader(); renderDetails();
    }
  });
  socket.on('ROOM_MEMBER_UPDATED', async (e) => {
    if (isActive('room', e.roomId)) { await loadMembers(); renderDetails(); }
  });
  socket.on('ROOM_DELETED', (e) => {
    const r = state.rooms.get(e.roomId);
    state.rooms.delete(e.roomId);
    if (isActive('room', e.roomId)) { closeChat(); toast(`${r ? r.name : 'A room'} was deleted`); }
    renderSidebar();
  });
  socket.on('ERROR', (e) => {
    if (e.clientMessageId && state.pending.has(e.clientMessageId)) {
      const p = state.pending.get(e.clientMessageId);
      p.optimistic.localStatus = 'FAILED';
      replaceRow(p.optimistic);
    }
    toast(e.message || 'Error', 'error');
  });
  socket.on('state', ({ state: s, info }) => {
    const label = { connecting: 'Connecting…', open: 'Online', reconnecting: `Reconnecting in ${info}s…`, closed: 'Offline' }[s] || s;
    el.connState.textContent = label;
    el.connState.classList.toggle('text-success', s === 'open');
    el.banner.textContent = s === 'reconnecting' ? `Connection lost. Reconnecting in ${info}s…` : 'Connecting…';
    el.banner.classList.toggle('hidden', s === 'open' || s === 'idle');
    if (s === 'reconnecting' || s === 'closed') state.wasDisconnected = true;
  });
  socket.on('session-ended', () => { location.href = '/login.html?expired=1'; });
  socket.on('too-many', () => toast('Too many open tabs for this account', 'error'));

  function typingForActive(e) {
    return state.active && ((state.active.kind === 'conversation' && e.conversationId === state.active.id) ||
      (state.active.kind === 'room' && e.roomId === state.active.id));
  }

  function refreshPresence() {
    $$('[data-presence-user]').forEach(d => d.classList.toggle('online', state.online.has(Number(d.dataset.presenceUser))));
    renderHeader();
    if (!el.shell.classList.contains('details-hidden')) renderDetails();
  }

  async function resyncActive() {
    const { kind, id } = state.active;
    try {
      const url = kind === 'conversation' ? `/api/conversations/${id}/messages?size=50` : `/api/rooms/${id}/messages?size=50`;
      const page = await api.get(url);
      if (!isActive(kind, id)) return;
      page.items.slice().reverse().forEach(m => {
        if (state.byId.has(m.messageId)) applyUpdate(m);
        else if (m.clientMessageId && state.pending.has(m.clientMessageId)) reconcilePending(m);
        else appendMessage(m);
      });
      ackHistory(page.items);
      markRead();
    } catch (e) { /* ignore */ }
  }

  function closeChat() {
    state.active = null;
    el.view.classList.add('hidden');
    el.welcome.classList.remove('hidden');
    el.shell.classList.remove('chat-open');
    el.shell.classList.add('details-hidden');
    try { history.replaceState(null, '', '/chat.html'); } catch (e) { /* */ }
  }

  // ================================================================== details panel
  async function loadMembers() {
    if (!state.active || state.active.kind !== 'room') return;
    try {
      state.members = await api.get(`/api/rooms/${state.active.id}/members`);
      const mine = state.members.find(m => m.userId === me.id);
      state.myRole = mine ? mine.role : null;
      state.members.forEach(m => { if (m.online) state.online.add(m.userId); });
      renderHeader();
    } catch (e) { state.members = []; }
  }

  async function renderDetails() {
    if (el.shell.classList.contains('details-hidden') || !state.active) return;
    const dto = activeDto();
    if (!dto) return;
    const body = clear(el.details);
    if (state.active.kind === 'conversation') {
      const u = { ...dto.otherUser, online: state.online.has(dto.otherUser.id) };
      body.appendChild(h('div', { class: 'details-hero' },
        avatar(u, 'xl', { presence: true }),
        h('h5', { class: 'fw-bold mb-0' }, u.displayName),
        h('div', { class: 'text-muted-cf small' }, '@' + u.username),
        h('div', { class: 'small mt-1 ' + (u.online ? 'text-success' : 'text-muted-cf') }, CF.presenceText(u)),
        u.bio ? h('p', { class: 'small mt-3 mb-0' }, u.bio) : null,
        h('a', { class: 'btn btn-soft btn-sm mt-3', href: `/profile.html?id=${u.id}` }, icon('person', 'me-1'), 'View profile')));
    } else {
      const canMod = canModerate();
      body.appendChild(h('div', { class: 'details-hero' },
        avatar({ id: 'room' + dto.id, name: dto.name }, 'xl', { room: true }),
        h('h5', { class: 'fw-bold mb-1' }, dto.name),
        h('span', { class: 'badge badge-soft' }, dto.visibility === 'PRIVATE' ? 'Private room' : 'Public room'),
        dto.description ? h('p', { class: 'small text-muted-cf mt-3 mb-0' }, dto.description) : null,
        h('div', { class: 'd-flex gap-2 justify-content-center mt-3' },
          canMod ? h('a', { class: 'btn btn-soft btn-sm', href: `/rooms.html?manage=${dto.id}` }, icon('sliders', 'me-1'), 'Manage') : null,
          state.myRole !== 'OWNER' ? h('button', { class: 'btn btn-outline-danger btn-sm', onclick: leaveActiveRoom }, icon('box-arrow-left', 'me-1'), 'Leave') : null)));

      if (canMod) {
        const input = h('input', { class: 'form-control form-control-sm', placeholder: 'Add member by username…' });
        const results = h('div');
        input.addEventListener('input', CF.debounce(async () => {
          clear(results);
          const q = input.value.trim();
          if (q.length < 2) return;
          const page = await api.get('/api/users/search?size=5&q=' + encodeURIComponent(q));
          const memberIds = new Set(state.members.map(m => m.userId));
          page.items.filter(u => !memberIds.has(u.id)).forEach(u => results.appendChild(h('button', {
            class: 'member-row w-100 border-0 bg-transparent text-start', onclick: async () => {
              try { await api.post(`/api/rooms/${dto.id}/members`, { userId: u.id }); input.value = ''; clear(results); }
              catch (e) { toast(errorMessage(e), 'error'); }
            } }, avatar(u, 'xs'), h('span', { class: 'truncate' }, u.displayName), icon('plus-circle', 'ms-auto text-primary'))));
        }, 250));
        body.appendChild(h('div', { class: 'mb-3' }, input, results));
      }

      body.appendChild(h('div', { class: 'list-section-title px-0' }, `Members · ${state.members.length}`));
      state.members.forEach(m => body.appendChild(h('div', { class: 'member-row' },
        avatar({ id: m.userId, displayName: m.displayName, avatarUrl: m.avatarUrl, online: state.online.has(m.userId) }, 'sm', { presence: true }),
        h('div', { class: 'min-w-0 flex-grow-1' },
          h('div', { class: 'fw-600 truncate small' }, m.displayName, m.userId === me.id ? ' (you)' : ''),
          h('div', { class: 'small-2 text-muted-cf' }, state.online.has(m.userId) ? 'Online' : 'Last seen ' + CF.fmtRelative(m.lastSeenAt))),
        m.role !== 'MEMBER' ? h('span', { class: `role-badge ${m.role === 'OWNER' ? 'owner' : ''}` }, m.role) : null,
        m.userId !== me.id && m.role !== 'OWNER' && (state.myRole === 'OWNER' || (state.myRole === 'ADMIN' && m.role === 'MEMBER'))
          ? h('button', { class: 'btn btn-ghost btn-sm', title: 'Remove member', onclick: () => removeMember(dto.id, m) }, icon('person-x')) : null,
        m.userId !== me.id && m.role !== 'OWNER' ? h('button', { class: 'btn btn-ghost btn-sm', title: 'Message', onclick: () => startConversation(m.userId) }, icon('chat')) : null)));
    }

    // shared media
    const mediaBox = h('div', { class: 'media-grid' });
    body.appendChild(h('div', { class: 'list-section-title px-0 mt-3' }, 'Shared media & files'));
    body.appendChild(mediaBox);
    try {
      const url = state.active.kind === 'conversation' ? `/api/conversations/${dto.id}/media?limit=12` : `/api/rooms/${dto.id}/media?limit=12`;
      const media = await api.get(url);
      if (!media.length) mediaBox.replaceWith(h('div', { class: 'small text-muted-cf' }, 'Nothing shared yet.'));
      media.forEach(m => {
        const a = m.attachment;
        mediaBox.appendChild(a.kind === 'IMAGE'
          ? h('a', { href: '#', title: a.filename, onclick: (e) => { e.preventDefault(); CF.lightbox(a.previewUrl); } }, h('img', { src: a.previewUrl, alt: a.filename, loading: 'lazy' }))
          : h('a', { href: a.downloadUrl, title: a.filename, download: a.filename }, icon(a.kind === 'PDF' ? 'file-earmark-pdf' : 'file-earmark-text')));
      });
    } catch (e) { /* ignore */ }

    // active users
    try {
      const online = await api.get('/api/users/online');
      body.appendChild(h('div', { class: 'list-section-title px-0 mt-3' }, `Active now · ${online.length}`));
      if (!online.length) body.appendChild(h('div', { class: 'small text-muted-cf' }, 'Nobody else is online.'));
      online.slice(0, 20).forEach(u => body.appendChild(h('button', { class: 'member-row w-100 border-0 bg-transparent text-start', onclick: () => startConversation(u.id) },
        avatar({ ...u, online: true }, 'xs', { presence: true }), h('span', { class: 'small truncate' }, u.displayName))));
    } catch (e) { /* ignore */ }
  }

  async function leaveActiveRoom() {
    const dto = activeDto();
    if (!dto || !await CF.confirmDialog(`Leave ${dto.name}?`, 'Leave')) return;
    try { await api.post(`/api/rooms/${dto.id}/leave`); } catch (e) { toast(errorMessage(e), 'error'); }
  }

  async function removeMember(roomId, m) {
    if (!await CF.confirmDialog(`Remove ${m.displayName} from the room?`, 'Remove')) return;
    try { await api.del(`/api/rooms/${roomId}/members/${m.userId}`); } catch (e) { toast(errorMessage(e), 'error'); }
  }

  // ================================================================== search modal
  const searchModal = new bootstrap.Modal($('#searchModal'));
  $('#openSearch').addEventListener('click', () => { $('#searchScope').value = 'all'; searchModal.show(); });
  $('#chatSearchBtn').addEventListener('click', () => { $('#searchScope').value = 'current'; searchModal.show(); });
  $('#searchModal').addEventListener('shown.bs.modal', () => $('#searchQ').focus());
  $('#searchForm').addEventListener('submit', async (e) => {
    e.preventDefault();
    const q = $('#searchQ').value.trim();
    const out = clear($('#searchResults'));
    if (q.length < 2) return;
    const params = new URLSearchParams({ q, size: '30' });
    if ($('#searchScope').value === 'current' && state.active) params.set(state.active.kind === 'conversation' ? 'conversationId' : 'roomId', state.active.id);
    const from = $('#searchFrom').value, to = $('#searchTo').value;
    if (from) params.set('from', new Date(from + 'T00:00:00').toISOString());
    if (to) { const d = new Date(to + 'T00:00:00'); d.setDate(d.getDate() + 1); params.set('to', d.toISOString()); }
    out.appendChild(h('div', { class: 'text-muted-cf small' }, 'Searching…'));
    try {
      const page = await api.get('/api/messages/search?' + params);
      clear(out);
      out.appendChild(h('div', { class: 'small text-muted-cf mb-2' }, `${page.totalElements} result${page.totalElements === 1 ? '' : 's'}`));
      page.items.forEach(m => {
        const chatName = m.conversationId
          ? (state.conversations.get(m.conversationId) || { otherUser: { displayName: 'Direct message' } }).otherUser.displayName
          : '#' + ((state.rooms.get(m.roomId) || {}).name || 'room');
        out.appendChild(h('button', { class: 'search-hit', onclick: () => {
          searchModal.hide();
          openChat(m.conversationId ? 'conversation' : 'room', m.conversationId || m.roomId, { focusMessageId: m.messageId, force: !messageIsForActive(m) });
          if (messageIsForActive(m)) locateMessage(m.messageId);
        } },
          h('div', { class: 'd-flex justify-content-between small mb-1' },
            h('span', { class: 'fw-600' }, m.senderDisplayName, h('span', { class: 'text-muted-cf fw-normal' }, ' in ', chatName)),
            h('span', { class: 'text-muted-cf' }, new Date(m.timestamp).toLocaleString())),
          highlight(m.content || '', q)));
      });
    } catch (err) { clear(out).appendChild(h('div', { class: 'text-danger small' }, errorMessage(err))); }
  });

  function highlight(text, q) {
    const span = h('div', { class: 'small' });
    const lower = text.toLowerCase(), ql = q.toLowerCase();
    let i = 0;
    while (i < text.length) {
      const j = lower.indexOf(ql, i);
      if (j < 0) { span.appendChild(document.createTextNode(text.slice(i))); break; }
      span.appendChild(document.createTextNode(text.slice(i, j)));
      span.appendChild(h('mark', null, text.slice(j, j + q.length)));
      i = j + q.length;
    }
    return span;
  }

  // ================================================================== boot
  try { await loadSidebar(); } catch (e) { toast(errorMessage(e), 'error'); }
  socket.connect();
  const params = new URLSearchParams(location.search);
  if (params.get('c')) openChat('conversation', Number(params.get('c')));
  else if (params.get('r')) { state.tab = 'rooms'; syncTabs(); renderSidebar(); openChat('room', Number(params.get('r'))); }
  else if (params.get('user')) startConversation(Number(params.get('user')));
  window.addEventListener('beforeunload', () => socket.close());
})();
