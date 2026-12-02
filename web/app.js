const connect = document.querySelector('#connect');
connect.addEventListener('click', () => {
  const value = document.querySelector('#host').value.trim();
  const message = document.querySelector('#message');
  if (!value) {
    message.textContent = 'Enter the local host address shown by the Android app.';
    return;
  }
  message.textContent = 'Connection is not available in this scaffold yet. The host API and secure pairing are the next implementation milestone.';
});
