(async () => {
  CF.bindThemeToggles();
  const me = await CF.currentUser();
  if (me) {
    ['navLogin', 'navRegister'].forEach(id => CF.$('#' + id).classList.add('hidden'));
    CF.$('#navOpen').classList.remove('hidden');
    CF.$('#heroRegister').textContent = 'Open your chats';
    CF.$('#heroRegister').href = '/chat.html';
    CF.$('#heroLogin').classList.add('hidden');
  }
})();
