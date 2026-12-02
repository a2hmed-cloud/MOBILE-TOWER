const connect = document.querySelector('#connect');
const hostInput = document.querySelector('#host');
const message = document.querySelector('#message');

connect.addEventListener('click', () => {
  const value = hostInput.value.trim();
  if (!value) {
    message.textContent = 'Enter the local host address shown by the Android app (e.g. http://192.168.1.42:8765).';
    return;
  }
  const normalized = /^https?:\/\//i.test(value) ? value : `http://${value}`;
  try {
    const parsed = new URL(normalized);
    message.textContent = `Opening MOBILE TOWER host at ${parsed.origin}…`;
    window.location.href = parsed.toString();
  } catch (_) {
    message.textContent = 'Invalid host address format. Example: http://192.168.1.42:8765';
  }
});
