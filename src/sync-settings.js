(() => {
  const $ = selector => document.querySelector(selector);
  let current;
  let busy = false;
  let expires;
  function hideInvite() {
    clearTimeout(expires);
    $('#sync-qr-dialog').close();
    $('#sync-invite-box').hidden = true;
    $('#sync-qr').removeAttribute('src');
    $('#sync-payload').value = '';
  }
  function render(state) {
    current = state;
    $('#sync-start').disabled = busy || state.running || !$('#sync-address').value;
    $('#sync-stop').disabled = busy || !state.running;
    $('#sync-invite').disabled = busy || !state.running || Boolean(state.pending);
    $('#sync-address').disabled = busy || state.running;
    $('#sync-status').textContent = state.error || (state.running ? `연결 대기 중 · ${state.address}` : '서버가 꺼져 있습니다.');
    if (!state.running || state.pending) hideInvite();
    $('#sync-pending').hidden = !state.pending;
    $('#sync-pending-name').textContent = state.pending ? `${state.pending.name} 기기가 연결을 요청했습니다.` : '';
    $('#sync-approve').disabled = $('#sync-deny').disabled = busy;
    $('#sync-devices').replaceChildren();
    for (const device of state.devices) {
      const row = document.createElement('div');
      row.className = 'setting-row';
      const name = document.createElement('span'); name.textContent = device.name;
      const remove = document.createElement('button'); remove.textContent = '연결 해제'; remove.className = 'text-button danger';
      remove.disabled = busy; remove.onclick = () => action('revoke', device.id);
      row.append(name, remove); $('#sync-devices').append(row);
    }
    if (!state.devices.length) $('#sync-devices').textContent = '등록된 기기가 없습니다.';
  }
  async function action(kind, value) {
    if (busy || !current) return;
    busy = true;
    render(current);
    try {
      const state = await window.player.syncAction(kind, value);
      busy = false;
      render(state);
      if (state.qr) {
        $('#sync-qr').src = state.qr;
        $('#sync-payload').value = state.payload;
        $('#sync-invite-box').hidden = false;
        $('#sync-copy-status').textContent = 'PC 주소만 입력하면 연결되지 않습니다. 전체 연결 정보를 복사해 폰에 붙여넣으세요.';
        $('#sync-qr-dialog').showModal();
        clearTimeout(expires); expires = setTimeout(hideInvite, 120000);
      }
    } catch { busy = false; $('#sync-status').textContent = '요청에 실패했습니다. 설정 창을 다시 열어주세요.'; }
  }
  $('#sync-start').onclick = () => action('start', $('#sync-address').value);
  $('#sync-stop').onclick = () => action('stop');
  const allowFirewall = $('#sync-allow-firewall');
  const removeFirewall = $('#sync-remove-firewall');
  const firewallStatus = $('#sync-firewall-status');
  async function updateFirewall(allow) {
    allowFirewall.disabled = removeFirewall.disabled = true;
    firewallStatus.textContent = 'Windows 관리자 승인 및 방화벽 설정을 기다리는 중…';
    try {
      firewallStatus.textContent = await window.player.syncUpdateFirewall(allow);
    } catch {
      firewallStatus.textContent = '방화벽 설정을 요청하지 못했습니다.';
    } finally {
      allowFirewall.disabled = removeFirewall.disabled = false;
    }
  }
  allowFirewall.onclick = () => updateFirewall(true);
  removeFirewall.onclick = () => updateFirewall(false);
  $('#sync-invite').onclick = () => action('invite');
  $('#sync-show-qr').onclick = () => $('#sync-qr-dialog').showModal();
  $('#sync-qr-close').onclick = () => $('#sync-qr-dialog').close();
  $('#sync-qr-dialog').addEventListener('keydown', event => { if (event.key === 'Escape') event.stopPropagation(); });
  $('#sync-copy').onclick = async () => {
    try {
      await navigator.clipboard.writeText($('#sync-payload').value);
      $('#sync-copy-status').textContent = '전체 연결 정보를 복사했습니다. 폰의 수동 연결 정보 칸에 붙여넣으세요.';
    } catch {
      $('#sync-payload').focus(); $('#sync-payload').select();
      $('#sync-copy-status').textContent = '자동 복사하지 못했습니다. 선택된 내용을 Ctrl+C로 복사해주세요.';
    }
  };
  $('#sync-approve').onclick = () => action('approve', current.pending?.id);
  $('#sync-deny').onclick = () => action('deny', current.pending?.id);
  $('#sync-address').onchange = () => current && render(current);
  async function refresh() {
    if (busy) return;
    try { render(await window.player.syncState()); } catch { $('#sync-status').textContent = '연동 상태를 확인하지 못했습니다.'; }
  }
  Promise.all([window.player.syncAddresses(), window.player.syncState()]).then(([addresses, state]) => {
    for (const item of addresses) {
      const option = document.createElement('option'); option.value = item.address; option.textContent = `${item.name} · ${item.address}`;
      $('#sync-address').append(option);
    }
    if (state.running) $('#sync-address').value = new URL(state.address).hostname;
    render(state);
    if (!addresses.length && !state.running) $('#sync-status').textContent = '사용할 사설 네트워크가 없습니다. Windows 네트워크 프로필을 확인해주세요.';
  }).catch(() => { $('#sync-status').textContent = '네트워크 정보를 확인하지 못했습니다.'; });
  const timer = setInterval(() => { if (!$('#sync-panel').hidden) refresh(); }, 1000);
  window.addEventListener('beforeunload', () => { clearInterval(timer); hideInvite(); });
})();
