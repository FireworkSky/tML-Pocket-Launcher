// Framework WebMessagePort for Android WebViews predating WEB_MESSAGE_LISTENER.
(() => {
  if (location.origin !== 'https://appassets.androidplatform.net' || window !== window.top) return;
  const name = location.pathname === '/game.html' ? 'GameOverlayNative' : 'LauncherNative';
  if (window[name]) return;
  let port;
  const pending = [];
  const bridge = { onmessage: null, postMessage(data) {
    if (port) port.postMessage(data);
    else pending.push(data);
  } };
  window[name] = bridge;
  window.addEventListener('message', event => {
    if (port || event.source !== null || event.data !== name || event.ports.length !== 1) return;
    port = event.ports[0];
    port.onmessage = message => bridge.onmessage && bridge.onmessage(message);
    for (const data of pending.splice(0)) port.postMessage(data);
  });
})();
