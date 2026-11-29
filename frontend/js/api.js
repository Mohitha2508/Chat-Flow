/* =====================================================================
   Chat Flow shared client library
   - fetch wrapper with CSRF header and JSON envelope handling
   - safe DOM builder (text only, never innerHTML with user data)
   - formatting, avatars, toasts, theme toggle, auth guard
   ===================================================================== */
const CF = (() => {
  'use strict';

  // ---------------------------------------------------------------- HTTP
  function readCookie(name) {
    const m = document.cookie.match(new RegExp('(?:^|; )' + name.replace(/[-.]/g, '\\$&') + '=([^;]*)'));
    return m ? decodeURIComponent(m[1]) : null;
  }

  async function ensureCsrf() {
    if (!readCookie('XSRF-TOKEN')) await fetch('/api/auth/csrf', { credentials: 'same-origin' });
  }

  class ApiError extends Error {
    constructor(status, code, message, details) {
      super(message || 'Request failed');
      this.status = status; this.code = code; this.details = details || {};
    }
  }

  async function request(method, url, body, opts = {}) {
    const headers = { 'Accept': 'application/json' };
    const unsafe = !['GET', 'HEAD'].includes(method);
    if (unsafe) {
      await ensureCsrf();
      const token = readCookie('XSRF-TOKEN');
      if (token) headers['X-XSRF-TOKEN'] = token;
    }
    let payload = body;
    if (body !== undefined && !(body instanceof FormData)) {
      headers['Content-Type'] = 'application/json';
      payload = JSON.stringify(body);
    }
    let res;
    try {
      res = await fetch(url, { method, headers, body: payload, credentials: 'same-origin' });
    } catch (e) {
      throw new ApiError(0, 'NETWORK', 'Network error. Check your connection.');
    }
    let json = null;
    const ct = res.headers.get('content-type') || '';
    if (ct.includes('application/json')) {
      try { json = await res.json(); } catch (e) { json = null; }
    }
    if (!res.ok || (json && json.success === false)) {
      const err = json && json.error ? json.error : {};
      const apiErr = new ApiError(res.status, err.code || 'HTTP_' + res.status, err.message || res.statusText, err.details);
      if (res.status === 401 && !opts.allow401) {
        redirectToLogin();
      }
      throw apiErr;
    }
    return json ? json.data : null;
  }

  const api = {
    get: (u, o) => request('GET', u, undefined, o),
    post: (u, b, o) => request('POST', u, b === undefined ? {} : b, o),
    put: (u, b, o) => request('PUT', u, b, o),
    del: (u, o) => request('DELETE', u, undefined, o),
    upload: (u, file) => { const fd = new FormData(); fd.append('file', file); return request('POST', u, fd); },
  };

  function redirectToLogin() {
    const here = location.pathname + location.search;
    if (!/login\.html|register\.html|index\.html|^\/$/.test(location.pathname)) {
      location.href = '/login.html?next=' + encodeURIComponent(here);
    }
  }

  /** Resolves with the signed-in user or redirects to login. */
  async function requireAuth() {
    try {
      return await api.get('/api/auth/me', { allow401: true });
    } catch (e) {
      redirectToLogin();
      throw e;
    }
  }

  async function currentUser() {
    try { return await api.get('/api/auth/me', { allow401: true }); } catch (e) { return null; }
  }

  async function logout() {
    try { await api.post('/api/auth/logout'); } catch (e) { /* ignore */ }
    location.href = '/login.html';
  }

  // ---------------------------------------------------------------- DOM
  /** h('div', {class: 'x', onclick: fn}, 'text', child) - strings become text nodes (XSS-safe). */
  function h(tag, attrs, ...children) {
    const el = document.createElement(tag);
    if (attrs) {
      for (const [k, v] of Object.entries(attrs)) {
        if (v === null || v === undefined || v === false) continue;
        if (k === 'class') el.className = v;
        else if (k === 'dataset') Object.assign(el.dataset, v);
        else if (k.startsWith('on') && typeof v === 'function') el.addEventListener(k.slice(2), v);
        else if (k === 'text') el.textContent = v;
        else el.setAttribute(k, v === true ? '' : String(v));
      }
    }
    for (const c of children.flat(Infinity)) {
      if (c === null || c === undefined || c === false) continue;
      el.appendChild(c instanceof Node ? c : document.createTextNode(String(c)));
    }
    return el;
  }

  const $ = (sel, root = document) => root.querySelector(sel);
  const $$ = (sel, root = document) => Array.from(root.querySelectorAll(sel));
  const icon = (name, cls = '') => h('i', { class: `bi bi-${name} ${cls}`.trim(), 'aria-hidden': 'true' });
  function clear(el) { while (el.firstChild) el.removeChild(el.firstChild); return el; }

  // ---------------------------------------------------------------- formatting
  const palette = ['#4f46e5', '#0f766e', '#b45309', '#be185d', '#1d4ed8', '#7c3aed', '#0e7490', '#4d7c0f', '#9333ea', '#c2410c'];
  function colorFor(seed) {
    let hsh = 0;
    const s = String(seed || '?');
    for (let i = 0; i < s.length; i++) hsh = (hsh * 31 + s.charCodeAt(i)) >>> 0;
    return palette[hsh % palette.length];
  }
  function initials(name) {
    const parts = String(name || '?').trim().split(/\s+/).filter(Boolean);
    return ((parts[0] || '?')[0] + (parts.length > 1 ? parts[parts.length - 1][0] : '')).toUpperCase();
  }

  /** Avatar element with optional presence dot. user: {id, displayName, avatarUrl, online} */
  function avatar(user, size = '', opts = {}) {
    const el = h('span', { class: `avatar ${size} ${opts.room ? 'room' : ''}`.trim(), title: user.displayName || user.name || '' });
    if (user.avatarUrl) {
      el.appendChild(h('img', { src: user.avatarUrl, alt: '' }));
    } else {
      el.style.background = colorFor(user.id || user.name || user.displayName);
      el.textContent = opts.room ? (user.name || '#')[0].toUpperCase() : initials(user.displayName || user.username || user.name);
    }
    if (opts.presence) {
      el.appendChild(h('span', { class: 'presence-dot' + (user.online ? ' online' : ''), dataset: { presenceUser: user.id } }));
    }
    return el;
  }

  function fmtTime(iso) {
    if (!iso) return '';
    return new Date(iso).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
  }
  function fmtDay(iso) {
    const d = new Date(iso);
    const today = new Date();
    const yest = new Date(); yest.setDate(today.getDate() - 1);
    if (d.toDateString() === today.toDateString()) return 'Today';
    if (d.toDateString() === yest.toDateString()) return 'Yesterday';
    return d.toLocaleDateString([], { weekday: 'short', day: 'numeric', month: 'short', year: d.getFullYear() === today.getFullYear() ? undefined : 'numeric' });
  }
  function fmtShort(iso) {
    if (!iso) return '';
    const d = new Date(iso);
    const now = new Date();
    if (d.toDateString() === now.toDateString()) return fmtTime(iso);
    if (now - d < 6 * 864e5) return d.toLocaleDateString([], { weekday: 'short' });
    return d.toLocaleDateString([], { day: 'numeric', month: 'short' });
  }
  function fmtRelative(iso) {
    if (!iso) return 'never';
    const diff = (Date.now() - new Date(iso).getTime()) / 1000;
    if (diff < 60) return 'just now';
    if (diff < 3600) return Math.floor(diff / 60) + ' min ago';
    if (diff < 86400) return Math.floor(diff / 3600) + ' h ago';
    return new Date(iso).toLocaleString([], { day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' });
  }
  function fmtBytes(n) {
    if (n < 1024) return n + ' B';
    if (n < 1048576) return (n / 1024).toFixed(1) + ' KB';
    return (n / 1048576).toFixed(1) + ' MB';
  }
  function presenceText(user) {
    return user.online ? 'Online' : 'Last seen ' + fmtRelative(user.lastSeenAt);
  }

  // ---------------------------------------------------------------- UI helpers
  function toast(message, type = 'info', ms = 3800) {
    let stack = $('.toast-stack');
    if (!stack) { stack = h('div', { class: 'toast-stack', role: 'status', 'aria-live': 'polite' }); document.body.appendChild(stack); }
    const ic = type === 'error' ? 'exclamation-octagon' : type === 'success' ? 'check-circle' : 'info-circle';
    const t = h('div', { class: `cf-toast ${type}` }, icon(ic), h('div', null, message));
    stack.appendChild(t);
    setTimeout(() => t.remove(), ms);
  }

  function errorMessage(e) {
    if (e && e.details && Object.keys(e.details).length) {
      return Object.entries(e.details).map(([k, v]) => `${k}: ${v}`).join(' • ');
    }
    return (e && e.message) || 'Something went wrong';
  }

  function toggleTheme() {
    const next = document.documentElement.getAttribute('data-bs-theme') === 'dark' ? 'light' : 'dark';
    document.documentElement.setAttribute('data-bs-theme', next);
    try { localStorage.setItem('cf-theme', next); } catch (e) { /* ignore */ }
    $$('[data-theme-icon]').forEach(i => { i.className = 'bi bi-' + (next === 'dark' ? 'sun' : 'moon-stars'); });
  }
  function bindThemeToggles() {
    const dark = document.documentElement.getAttribute('data-bs-theme') === 'dark';
    $$('[data-theme-icon]').forEach(i => { i.className = 'bi bi-' + (dark ? 'sun' : 'moon-stars'); });
    $$('[data-action="toggle-theme"]').forEach(b => b.addEventListener('click', toggleTheme));
  }

  function lightbox(src) {
    const lb = h('div', { class: 'lightbox', role: 'dialog', 'aria-label': 'Image preview', onclick: () => lb.remove() },
      h('img', { src, alt: 'Attachment' }));
    document.addEventListener('keydown', function esc(e) { if (e.key === 'Escape') { lb.remove(); document.removeEventListener('keydown', esc); } });
    document.body.appendChild(lb);
  }

  function confirmDialog(message, okLabel = 'Confirm', danger = true) {
    return new Promise(resolve => {
      const modalEl = h('div', { class: 'modal fade', tabindex: '-1' },
        h('div', { class: 'modal-dialog modal-dialog-centered modal-sm' },
          h('div', { class: 'modal-content p-2' },
            h('div', { class: 'modal-body' }, h('p', { class: 'mb-0' }, message)),
            h('div', { class: 'modal-footer border-0' },
              h('button', { class: 'btn btn-ghost', 'data-bs-dismiss': 'modal' }, 'Cancel'),
              h('button', { class: `btn ${danger ? 'btn-danger' : 'btn-primary'}`, 'data-ok': '1' }, okLabel)))));
      document.body.appendChild(modalEl);
      const m = new bootstrap.Modal(modalEl);
      let result = false;
      modalEl.querySelector('[data-ok]').addEventListener('click', () => { result = true; m.hide(); });
      modalEl.addEventListener('hidden.bs.modal', () => { modalEl.remove(); resolve(result); });
      m.show();
    });
  }

  function promptDialog(title, placeholder = '', initial = '') {
    return new Promise(resolve => {
      const input = h('textarea', { class: 'form-control', rows: '3', placeholder, maxlength: '500' });
      input.value = initial;
      const modalEl = h('div', { class: 'modal fade', tabindex: '-1' },
        h('div', { class: 'modal-dialog modal-dialog-centered' },
          h('div', { class: 'modal-content p-2' },
            h('div', { class: 'modal-header border-0' }, h('h5', { class: 'modal-title fw-bold' }, title)),
            h('div', { class: 'modal-body pt-0' }, input),
            h('div', { class: 'modal-footer border-0' },
              h('button', { class: 'btn btn-ghost', 'data-bs-dismiss': 'modal' }, 'Cancel'),
              h('button', { class: 'btn btn-primary', 'data-ok': '1' }, 'Save')))));
      document.body.appendChild(modalEl);
      const m = new bootstrap.Modal(modalEl);
      let result = null;
      modalEl.querySelector('[data-ok]').addEventListener('click', () => { result = input.value; m.hide(); });
      modalEl.addEventListener('shown.bs.modal', () => input.focus());
      modalEl.addEventListener('hidden.bs.modal', () => { modalEl.remove(); resolve(result); });
      m.show();
    });
  }

  function debounce(fn, ms) {
    let t;
    return (...a) => { clearTimeout(t); t = setTimeout(() => fn(...a), ms); };
  }

  function uuid() {
    if (crypto.randomUUID) return crypto.randomUUID();
    return 'id-' + Date.now().toString(36) + '-' + Math.random().toString(36).slice(2, 10);
  }

  /** Keeps the HTTP session alive while the user is active in an open tab. */
  function keepSessionAlive() {
    let lastActivity = Date.now();
    ['mousemove', 'keydown', 'touchstart', 'focus'].forEach(ev => window.addEventListener(ev, () => { lastActivity = Date.now(); }, { passive: true }));
    setInterval(() => {
      if (Date.now() - lastActivity < 10 * 60 * 1000) api.get('/api/auth/me').catch(() => {});
    }, 5 * 60 * 1000);
  }

  function setupNav(me) {
    $$('[data-me-name]').forEach(e => { e.textContent = me.displayName; });
    $$('[data-me-username]').forEach(e => { e.textContent = '@' + me.username; });
    $$('[data-me-avatar]').forEach(e => { clear(e).appendChild(avatar({ ...me, online: true }, e.dataset.size || 'sm', { presence: e.dataset.presence === '1' })); });
    $$('[data-admin-only]').forEach(e => e.classList.toggle('hidden', me.role !== 'ADMIN'));
    $$('[data-action="logout"]').forEach(b => b.addEventListener('click', logout));
    bindThemeToggles();
  }

  return {
    api, ApiError, requireAuth, currentUser, logout, h, $, $$, icon, clear, avatar, colorFor, initials,
    fmtTime, fmtDay, fmtShort, fmtRelative, fmtBytes, presenceText, toast, errorMessage, toggleTheme,
    bindThemeToggles, lightbox, confirmDialog, promptDialog, debounce, uuid, keepSessionAlive, setupNav, ensureCsrf,
  };
})();
