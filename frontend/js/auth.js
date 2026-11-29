/* Login and registration forms: client-side validation mirrors the server rules (server stays authoritative). */
(() => {
  const { $, api, errorMessage } = CF;
  CF.bindThemeToggles();
  CF.ensureCsrf();

  function nextUrl() {
    const n = new URLSearchParams(location.search).get('next');
    // Only allow same-site relative paths (no open redirect).
    return n && /^\/[A-Za-z0-9_\-./?=&%]*$/.test(n) && !n.startsWith('//') ? n : '/chat.html';
  }

  function setFieldError(form, name, msg) {
    const box = form.querySelector(`[data-for="${name}"]`);
    const input = form.querySelector(`[name="${name}"]`);
    if (input) input.classList.toggle('is-invalid', !!msg);
    if (box) { box.textContent = msg || ''; box.classList.toggle('hidden', !msg); }
  }

  function showError(el, msg) { el.textContent = msg; el.classList.toggle('hidden', !msg); }

  function busy(btn, spin, on) { btn.disabled = on; spin.classList.toggle('hidden', !on); }

  // --------------------------------------------------------------- login
  const loginForm = $('#loginForm');
  if (loginForm) {
    CF.currentUser().then(me => { if (me) location.href = nextUrl(); });
    const params = new URLSearchParams(location.search);
    if (params.has('expired')) showError($('#loginInfo'), 'Your session ended. Please sign in again.');

    loginForm.addEventListener('submit', async (e) => {
      e.preventDefault();
      const identifier = loginForm.identifier.value.trim();
      const password = loginForm.password.value;
      setFieldError(loginForm, 'identifier', identifier ? '' : 'Enter your username or e-mail');
      setFieldError(loginForm, 'password', password ? '' : 'Enter your password');
      if (!identifier || !password) return;
      showError($('#loginError'), '');
      busy($('#loginBtn'), $('#loginSpin'), true);
      try {
        await api.post('/api/auth/login', { identifier, password }, { allow401: true });
        location.href = nextUrl();
      } catch (err) {
        showError($('#loginError'), errorMessage(err));
        loginForm.password.value = '';
        loginForm.password.focus();
      } finally {
        busy($('#loginBtn'), $('#loginSpin'), false);
      }
    });
  }

  // --------------------------------------------------------------- register
  const regForm = $('#registerForm');
  if (regForm) {
    const meter = $('#pwMeter');
    regForm.password.addEventListener('input', () => {
      const v = regForm.password.value;
      let score = 0;
      if (v.length >= 8) score++;
      if (v.length >= 12) score++;
      if (/[A-Za-z]/.test(v) && /\d/.test(v)) score++;
      if (/[^A-Za-z0-9]/.test(v)) score++;
      const colors = ['#dc2626', '#f97316', '#eab308', '#22c55e', '#16a34a'];
      meter.style.width = (score / 4 * 100) + '%';
      meter.style.background = colors[score];
    });

    function validate() {
      const f = regForm;
      const errs = {};
      const u = f.username.value.trim();
      if (u.length < 3 || u.length > 32) errs.username = 'Must be 3-32 characters';
      else if (!/^[A-Za-z0-9_.]+$/.test(u)) errs.username = 'Letters, digits, "_" and "." only';
      if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(f.email.value.trim())) errs.email = 'Enter a valid e-mail address';
      const p = f.password.value;
      if (p.length < 8 || p.length > 72) errs.password = 'Must be 8-72 characters';
      else if (!/[A-Za-z]/.test(p) || !/\d/.test(p)) errs.password = 'Must contain a letter and a digit';
      if (f.confirmPassword.value !== p) errs.confirmPassword = 'Passwords do not match';
      ['username', 'email', 'password', 'confirmPassword'].forEach(n => setFieldError(f, n, errs[n]));
      return Object.keys(errs).length === 0;
    }

    regForm.addEventListener('submit', async (e) => {
      e.preventDefault();
      showError($('#registerError'), '');
      if (!validate()) return;
      busy($('#registerBtn'), $('#registerSpin'), true);
      try {
        await api.post('/api/auth/register', {
          username: regForm.username.value.trim(),
          email: regForm.email.value.trim(),
          displayName: regForm.displayName.value.trim() || null,
          password: regForm.password.value,
          confirmPassword: regForm.confirmPassword.value,
        }, { allow401: true });
        location.href = '/chat.html';
      } catch (err) {
        if (err.details) Object.entries(err.details).forEach(([k, v]) => setFieldError(regForm, k, v));
        showError($('#registerError'), err.message || errorMessage(err));
      } finally {
        busy($('#registerBtn'), $('#registerSpin'), false);
      }
    });
  }
})();
