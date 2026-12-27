/* NM Account 前端共享脚本：会话感知导航栏 + 通用工具 */
async function fetchMe() {
  try {
    const res = await fetch('/api/me');
    return res.ok ? await res.json() : null;
  } catch (e) { return null; }
}

function renderNavbar(me) {
  const el = document.getElementById('nav-right');
  if (!me) {
    el.innerHTML = `<a href="/status">查询审批状态</a><a href="/login.html">登录</a><a href="/register.html" class="btn">注册</a>`;
    return;
  }
  el.innerHTML = `
    <a href="/profile.html">${me.username}</a>
    ${me.role === 'admin' ? '<a href="/admin.html">管理后台</a>' : ''}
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
