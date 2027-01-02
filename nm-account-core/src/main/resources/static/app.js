/* NM Account 前端共享脚本：会话感知导航栏 + 通知中心 + 通用工具 */
async function fetchMe() {
  try {
    const res = await fetch('/api/me');
    return res.ok ? await res.json() : null;
  } catch (e) { return null; }
}

function escHtml(s) {
  return String(s == null ? '' : s)
    .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;').replace(/'/g, '&#39;');
}

const ICO_BELL = `<svg class="ico" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M18 8a6 6 0 0 0-12 0c0 7-3 9-3 9h18s-3-2-3-9"/><path d="M13.73 21a2 2 0 0 1-3.46 0"/></svg>`;
const ICO_LOGIN = `<svg class="ico" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><rect x="2" y="4" width="20" height="14" rx="2"/><path d="M8 21h8M12 18v3"/><path d="M9 11h6M13 9l2 2-2 2"/></svg>`;
const ICO_CHECK = `<svg class="ico" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M20 6 9 17l-5-5"/></svg>`;
const ICO_REFRESH = `<svg class="ico" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M21 12a9 9 0 1 1-2.64-6.36"/><path d="M21 3v6h-6"/></svg>`;
const ICO_X = `<svg class="ico" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M18 6 6 18M6 6l12 12"/></svg>`;

function renderNavbar(me) {
  const el = document.getElementById('nav-right');
  if (!el) return;
  if (!me) {
    el.innerHTML = `<a href="/status">查询审批状态</a><a href="/login.html">登录</a><a href="/register.html" class="btn">注册</a>`;
    return;
  }
  const unread = me.unread_notifications || 0;
  el.innerHTML = `
    <a href="/profile.html">账号中心</a>
    ${me.role === 'admin' ? '<a href="/admin.html">管理后台</a>' : ''}
    <button type="button" class="nav-bell" aria-label="通知中心" title="通知中心" onclick="openNotifications()">
      ${ICO_BELL}${unread > 0 ? `<span class="nav-bell-dot">${unread > 9 ? '9+' : unread}</span>` : ''}
    </button>
    <span class="nav-user">${escHtml(me.username)}</span>
    <a href="javascript:void(0)" onclick="logout()">退出</a>`;
}

async function logout() {
  await fetch('/api/logout', { method: 'POST' });
  location.href = '/';
}

function showMsg(id, text, ok) {
  const el = document.getElementById(id);
  if (!el) return;
  el.textContent = text;
  el.className = 'msg ' + (ok ? 'ok' : 'err');
  el.style.display = 'block';
}

function qs(name) {
  return new URLSearchParams(location.search).get(name);
}

/* 全局 toast 通知：toast('内容', 是否成功)；替代浏览器原生 alert */
function toast(message, ok = true) {
  let wrap = document.querySelector('.toast-wrap');
  if (!wrap) {
    wrap = document.createElement('div');
    wrap.className = 'toast-wrap';
    document.body.appendChild(wrap);
  }
  const el = document.createElement('div');
  el.className = 'toast ' + (ok ? 'toast-ok' : 'toast-err');
  el.textContent = message;
  wrap.appendChild(el);
  setTimeout(() => {
    el.classList.add('toast-hide');
    setTimeout(() => el.remove(), 320);
  }, 3200);
}

async function initNavbar() {
  renderNavbar(await fetchMe());
}

/* ---------- 通知中心（弹窗，按日期分组） ---------- */
const NOTIF_STATE = { tab: 'all', page: 1, size: 5, data: null, modal: null };
const WEEKDAYS = ['周日', '周一', '周二', '周三', '周四', '周五', '周六'];

function dateGroupLabel(iso) {
  const d = new Date(iso);
  if (isNaN(d.getTime())) return '更早';
  const now = new Date();
  const day = (x) => new Date(x.getFullYear(), x.getMonth(), x.getDate()).getTime();
  const diff = Math.round((day(now) - day(d)) / 86400000);
  if (diff === 0) return '今天';
  if (diff === 1) return '昨天';
  return `${d.getMonth() + 1}月${d.getDate()}日 · ${WEEKDAYS[d.getDay()]}`;
}

function relativeDays(iso) {
  const t = new Date(iso).getTime();
  if (isNaN(t)) return '';
  const diff = Date.now() - t;
  if (diff < 3600_000) return '刚刚';
  if (diff < 86400_000) return `${Math.floor(diff / 3600_000)} 小时前`;
  const days = Math.floor(diff / 86400_000);
  return days <= 30 ? `${days} 天前` : `${Math.floor(days / 30)} 个月前`;
}

async function openNotifications() {
  if (NOTIF_STATE.modal) return;
  const mask = document.createElement('div');
  mask.className = 'nm-modal-mask';
  mask.innerHTML = `<div class="nm-modal" role="dialog" aria-modal="true" aria-label="通知中心">
    <div class="nm-modal-head">
      <span class="nm-modal-ico">${ICO_BELL}</span>
      <button type="button" class="nm-icon-btn" aria-label="关闭" onclick="closeNotifications()">${ICO_X}</button>
    </div>
    <div id="nm-notif-body"></div>
  </div>`;
  mask.addEventListener('click', e => { if (e.target === mask) closeNotifications(); });
  document.body.appendChild(mask);
  document.body.style.overflow = 'hidden';
  NOTIF_STATE.modal = mask;
  document.addEventListener('keydown', notifEsc);
  await loadNotifications();
}

function notifEsc(e) { if (e.key === 'Escape') closeNotifications(); }

function closeNotifications() {
  if (NOTIF_STATE.modal) NOTIF_STATE.modal.remove();
  NOTIF_STATE.modal = null;
  document.body.style.overflow = '';
  document.removeEventListener('keydown', notifEsc);
}

async function loadNotifications() {
  const unread = NOTIF_STATE.tab === 'unread' ? '1' : '0';
  try {
    const res = await fetch(`/api/me/notifications?unread=${unread}&page=${NOTIF_STATE.page}&size=${NOTIF_STATE.size}`);
    if (!res.ok) throw new Error('加载失败');
    NOTIF_STATE.data = await res.json();
    renderNotifications();
    renderNavbar(await fetchMe());
  } catch (e) {
    const body = document.getElementById('nm-notif-body');
    if (body) body.innerHTML = `<div class="nm-empty">通知加载失败，请稍后重试</div>`;
  }
}

function renderNotifications() {
  const body = document.getElementById('nm-notif-body');
  if (!body || !NOTIF_STATE.data) return;
  const d = NOTIF_STATE.data;
  const list = d.list || [];
  const groups = new Map();
  for (const item of list) {
    const label = dateGroupLabel(item.created_at);
    if (!groups.has(label)) groups.set(label, []);
    groups.get(label).push(item);
  }
  const groupHtml = [...groups.entries()].map(([label, rows]) => `
    <div class="nm-notif-group">
      <div class="nm-notif-group-title">${escHtml(label)} <span>${rows.length} 条</span></div>
      ${rows.map(item => `
        <div class="nm-notif-item ${item.read_at ? '' : 'unread'}" data-id="${item.id}">
          <span class="nm-notif-ico">${ICO_LOGIN}</span>
          <div class="nm-notif-main">
            <div class="nm-notif-title">${escHtml(item.title)}</div>
            <div class="nm-notif-text">${escHtml(item.body || '')}</div>
            <div class="nm-notif-source">${escHtml(item.source || 'NM Account')} · ${escHtml(dateGroupLabel(item.created_at))}</div>
          </div>
          <div class="nm-notif-side">
            ${item.read_at ? '' : '<span class="nm-unread-dot" title="未读"></span>'}
            <span>${escHtml(relativeDays(item.created_at))}</span>
          </div>
        </div>`).join('')}
    </div>`).join('');

  const pager = d.pages > 1 ? `
    <div class="nm-notif-pager">
      <button type="button" class="nm-mini-btn" ${d.page <= 1 ? 'disabled' : ''} onclick="notifPage(${d.page - 1})">上一页</button>
      ${Array.from({ length: d.pages }, (_, i) => i + 1).map(n =>
        `<button type="button" class="nm-mini-btn ${n === d.page ? 'on' : ''}" onclick="notifPage(${n})">${n}</button>`).join('')}
      <button type="button" class="nm-mini-btn" ${d.page >= d.pages ? 'disabled' : ''} onclick="notifPage(${d.page + 1})">下一页</button>
    </div>` : '';

  body.innerHTML = `
    <div class="nm-notif-title-row"><h2>通知中心</h2><p>有 ${d.unread} 条未读，按日期整理。</p></div>
    <div class="nm-notif-toolbar">
      <div class="nm-seg">
        <button type="button" class="${NOTIF_STATE.tab === 'all' ? 'on' : ''}" onclick="notifTab('all')">全部</button>
        <button type="button" class="${NOTIF_STATE.tab === 'unread' ? 'on' : ''}" onclick="notifTab('unread')">未读 ${d.unread > 0 ? `<b>${d.unread}</b>` : ''}</button>
      </div>
      <div class="nm-notif-actions">
        <button type="button" class="nm-mini-btn" onclick="markAllRead()" ${d.unread === 0 ? 'disabled' : ''}>${ICO_CHECK} 全部已读</button>
        <button type="button" class="nm-mini-btn" aria-label="刷新" onclick="loadNotifications()">${ICO_REFRESH}</button>
      </div>
    </div>
    <div class="nm-notif-list">${groupHtml || '<div class="nm-empty">暂无通知</div>'}</div>
    <div class="nm-notif-foot">
      <span>第 ${list.length ? (d.page - 1) * NOTIF_STATE.size + 1 : 0}-${Math.min(d.page * NOTIF_STATE.size, d.total)} 条，共 ${d.total} 条</span>
      ${pager}
    </div>`;
}

function notifTab(tab) { NOTIF_STATE.tab = tab; NOTIF_STATE.page = 1; loadNotifications(); }
function notifPage(p) { NOTIF_STATE.page = p; loadNotifications(); }

async function markAllRead() {
  const res = await fetch('/api/me/notifications/read', {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, body: '{}'
  });
  if (res.ok) { toast('已全部标记为已读'); await loadNotifications(); }
}
