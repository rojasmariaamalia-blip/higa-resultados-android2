// Al tocar el ícono de la extensión se abre (o se muestra) el panel de HIGA Resultados.
chrome.action.onClicked.addListener(async () => {
  const url = chrome.runtime.getURL('panel.html');
  const [abierto] = await chrome.tabs.query({ url });
  if (abierto) {
    await chrome.tabs.update(abierto.id, { active: true });
    await chrome.windows.update(abierto.windowId, { focused: true });
  } else {
    await chrome.tabs.create({ url });
  }
});
