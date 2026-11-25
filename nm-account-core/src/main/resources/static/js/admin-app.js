/* 管理后台 · Vue 3（运行时构建 + 渲染函数：不触发 CSP 的 unsafe-eval） */
(function () {
  const { createApp, h, reactive, ref, computed, onMounted } = Vue;

  /** 用户表列定义：顺序即展示顺序；所有列均可勾选隐藏。 */
  const COLUMNS = [
    { key: 'id', label: 'ID' },
    { key: 'username', label: '用户名' },
    { key: 'real_name', label: '真实姓名' },
    { key: 'student_no', label: '学号' },
    { key: 'gender', label: '性别' },
    { key: 'role', label: '角色' },
    { key: 'created_at', label: '注册时间' },
    { key: 'actions', label: '操作' }
  ];
  const COLUMN_STORAGE_KEY = 'nm.admin.userColumns';

  const PASSWORD_CHARS = 'abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789';

  createApp({
    setup() {
      const tab = ref('users');
      const denied = ref(false);
      const users = ref([]);
      const plugins = ref([]);
      const userMsg = ref('');

      const settings = reactive({
        sitekey: '', secret: '', secretUnreadable: false,
        maxFailures: 5, lockMinutes: 15, windowMinutes: 15
      });
      const settingsMsg = reactive({ ts: '', rl: '' });
      const settingsMsgOk = reactive({ ts: true, rl: true });

      const visible = reactive(loadColumns());

      const modal = reactive({ open: false });
      const createForm = reactive({ username: '', password: '', realName: '', role: 'user' });
      const createMsg = reactive({ text: '', ok: true });
      const deleting = reactive({ id: null, until: 0 });
      // 删除二次确认有 3 秒窗口，用 1s 心跳让按钮文案与状态同步
      const nowTick = ref(Date.now());
      setInterval(() => {
        nowTick.value = Date.now();
        if (deleting.id !== null && nowTick.value > deleting.until) deleting.id = null;
      }, 1000);

      function loadColumns() {
        const defaults = {};
        COLUMNS.forEach((c) => { defaults[c.key] = true; });
        try {
          const saved = JSON.parse(localStorage.getItem(COLUMN_STORAGE_KEY) || '{}');
          COLUMNS.forEach((c) => {
            if (typeof saved[c.key] === 'boolean') defaults[c.key] = saved[c.key];
          });
        } catch (e) { /* 忽略损坏的本地配置 */ }
        return defaults;
      }

      function toggleColumn(key) {
        // 至少保留一列，避免出现完全空白的表格
        const shown = COLUMNS.filter((c) => visible[c.key]).length;
        if (visible[key] && shown <= 1) return;
        visible[key] = !visible[key];
        try {
          localStorage.setItem(COLUMN_STORAGE_KEY, JSON.stringify(visible));
        } catch (e) { /* 隐私模式下可能不可写 */ }
      }

      const shownColumns = computed(() => COLUMNS.filter((c) => visible[c.key]));

      function flashSettings(which, text, ok) {
        settingsMsg[which] = text;
        settingsMsgOk[which] = ok;
      }

      async function loadUsers() {
        const res = await fetch('/api/admin/users');
        if (!res.ok) {
          users.value = [];
          userMsg.value = res.status === 403 ? '需要管理员权限' : '请先登录';
          return;
        }
        userMsg.value = '';
        users.value = await res.json();
      }

      async function loadPlugins() {
        const res = await fetch('/api/plugins');
        if (res.ok) plugins.value = await res.json();
      }

      async function loadSettings() {
        const res = await fetch('/api/admin/settings');
        if (!res.ok) return;
        const data = await res.json();
        settings.sitekey = data['turnstile.sitekey'] || '';
        const secret = data['turnstile.secret'] || '';
        settings.secretUnreadable = secret === '!decrypt-failed!';
        settings.secret = settings.secretUnreadable ? '' : secret;
        settings.maxFailures = Number(data['security.login.max-failures'] || 5);
        settings.lockMinutes = Number(data['security.login.lock-minutes'] || 15);
        settings.windowMinutes = Number(data['security.login.window-minutes'] || 15);
      }

      function genPassword() {
        const bytes = new Uint8Array(12);
        crypto.getRandomValues(bytes);
        createForm.password = Array.from(bytes, (b) => PASSWORD_CHARS[b % PASSWORD_CHARS.length]).join('');
      }

      function openCreate() {
        createForm.username = '';
        createForm.password = '';
        createForm.realName = '';
        createForm.role = 'user';
        createMsg.text = '';
        modal.open = true;
      }

      async function createUser() {
        if (!/^[A-Za-z0-9_]{3,32}$/.test(createForm.username)) {
          createMsg.text = '用户名须为 3-32 位字母、数字或下划线';
          createMsg.ok = false;
          return;
        }
        if (createForm.password.length < 6 || createForm.password.length > 64) {
          createMsg.text = '密码长度须为 6-64 位';
          createMsg.ok = false;
          return;
        }
        const res = await fetch('/api/admin/users', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({
            username: createForm.username,
            password: createForm.password,
            realName: createForm.realName,
            role: createForm.role
          })
        });
        const data = await res.json().catch(() => ({}));
        if (res.ok) {
          modal.open = false;
          toast('账号已创建');
          loadUsers();
        } else {
          createMsg.text = data.message || data.error || '创建失败';
          createMsg.ok = false;
        }
      }

      async function removeUser(u) {
        if (deleting.id !== u.id || Date.now() > deleting.until) {
          deleting.id = u.id;
          deleting.until = Date.now() + 3000;
          toast('再次点击「确认删除」才会删除用户 ' + u.username, false);
          return;
        }
        deleting.id = null;
        const res = await fetch('/api/admin/users/' + u.id, { method: 'DELETE' });
        const data = await res.json().catch(() => ({}));
        toast(data.message || (res.ok ? '已删除' : '删除失败'), res.ok);
        if (res.ok) loadUsers();
      }

      async function saveTurnstile() {
        if (settings.secretUnreadable && !settings.secret.trim()) {
          flashSettings('ts', '原 Secret key 无法解密，请输入新的 Secret key 后再保存', false);
          return;
        }
        const payload = { 'turnstile.sitekey': settings.sitekey.trim() };
        if (!(settings.secretUnreadable && !settings.secret.trim())) {
          payload['turnstile.secret'] = settings.secret.trim();
        }
        const res = await fetch('/api/admin/settings', {
          method: 'PUT',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify(payload)
        });
        const data = await res.json().catch(() => ({}));
        flashSettings('ts', data.message || data.error || (res.ok ? '已保存' : '保存失败'), res.ok);
      }

      async function saveSecurity() {
        const nums = [settings.maxFailures, settings.lockMinutes, settings.windowMinutes];
        if (!(nums[0] >= 1 && nums[0] <= 100)) {
          return flashSettings('rl', '连续失败阈值需在 1–100 之间', false);
        }
        if (!(nums[1] >= 1 && nums[1] <= 1440)) {
          return flashSettings('rl', '锁定时长需在 1–1440 分钟之间', false);
        }
        if (!(nums[2] >= 1 && nums[2] <= 1440)) {
          return flashSettings('rl', '计数窗口需在 1–1440 分钟之间', false);
        }
        const res = await fetch('/api/admin/settings', {
          method: 'PUT',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({
            'security.login.max-failures': nums[0],
            'security.login.lock-minutes': nums[1],
            'security.login.window-minutes': nums[2]
          })
        });
        const data = await res.json().catch(() => ({}));
        flashSettings('rl', res.ok ? '已保存，约 10 秒内生效' : (data.message || data.error || '保存失败'), res.ok);
      }

      onMounted(async () => {
        const me = await fetchMe();
        if (!me) { location.href = '/login.html'; return; }
        initNavbar();
        if (me.role !== 'admin') { denied.value = true; return; }
        loadUsers();
        loadPlugins();
        loadSettings();
      });

      /* ---------- 视图 ---------- */

      const navItem = (key, label) => h('a', {
        class: tab.value === key ? 'active' : '',
        href: 'javascript:void(0)',
        onClick: () => { tab.value = key; }
      }, label);

      const msgLine = (state, text) => h('div', {
        class: 'msg ' + (state ? 'ok' : 'err'),
        style: text ? 'display:block' : 'display:none'
      }, text);

      function userTable() {
        const cols = shownColumns.value;
        return h('div', [
          h('div', { class: 'table-head' }, [
            h('h3', null, '用户管理'),
            h('button', { class: 'btn', onClick: openCreate }, '➕ 创建账号')
          ]),

          // 列显示控制：全部列都可勾选
          h('div', { class: 'col-toggle' }, [
            h('span', { class: 'col-toggle-label' }, '显示列：'),
            ...COLUMNS.map((c) => h('label', {
              key: c.key,
              class: 'col-chip' + (visible[c.key] ? ' on' : '')
            }, [
              h('input', {
                type: 'checkbox',
                checked: visible[c.key],
                onChange: () => toggleColumn(c.key)
              }),
              c.label
            ]))
          ]),

          h('table', null, [
            h('thead', null, [h('tr', null, cols.map((c) => h('th', { key: c.key }, c.label)))]),
            h('tbody', null, users.value.length === 0
              ? [h('tr', null, [h('td', {
                  colspan: Math.max(cols.length, 1),
                  style: 'color:var(--danger)'
                }, userMsg.value || '暂无数据')])]
              : users.value.map((u) => h('tr', { key: u.id }, cols.map((c) => renderUserCell(u, c))))
            )
          ])
        ]);
      }

      function renderUserCell(u, col) {
        switch (col.key) {
          case 'gender':
            return h('td', { key: col.key }, u.gender === 'male' ? '男' : (u.gender === 'female' ? '女' : '-'));
          case 'role':
            return h('td', { key: col.key }, [h('span', {
              class: 'badge ' + u.role
            }, u.role === 'admin' ? '管理员' : '用户')]);
          case 'created_at':
            return h('td', { key: col.key }, (u.created_at || '').replace('T', ' ').substring(0, 19));
          case 'actions':
            return h('td', { key: col.key }, [h('button', {
              class: 'btn danger small',
              onClick: () => removeUser(u)
            }, deleting.id === u.id && nowTick.value <= deleting.until ? '确认删除' : '删除')]);
          default: {
            const value = u[col.key];
            return h('td', { key: col.key }, value === null || value === undefined || value === '' ? '-' : value);
          }
        }
      }

      function pluginTable() {
        return h('div', [
          h('h3', { style: 'margin-bottom:16px;' }, '已加载插件'),
          h('table', null, [
            h('thead', null, [h('tr', null, ['ID', '名称', '版本', '状态'].map((t) => h('th', { key: t }, t)))]),
            h('tbody', null, plugins.value.map((p) => h('tr', { key: p.id }, [
              h('td', null, p.id),
              h('td', null, p.name),
              h('td', null, p.version),
              h('td', null, [h('span', { class: 'badge ok' }, '运行中')])
            ])))
          ]),
          h('p', { style: 'color:var(--muted);font-size:13px;margin-top:14px;' },
            '插件通过 SPI 机制在启动时自动装载，路由与扩展点统一注册到宿主。')
        ]);
      }

      function settingsPanel() {
        return h('div', [
          h('h3', { style: 'margin-bottom:6px;' }, 'Cloudflare Turnstile 人机验证'),
          h('p', { style: 'color:var(--muted);font-size:13px;margin-bottom:18px;' },
            '在 Cloudflare 控制台创建 Turnstile 站点后，将 Site key 与 Secret key 填入下方保存。两项均填写后注册页将显示人机验证；留空即关闭验证。'),

          h('label', null, 'Site key（公开，用于前端渲染组件）'),
          h('input', {
            value: settings.sitekey,
            placeholder: '例如 0x4AAAAAAAB...',
            style: 'margin-bottom:16px;',
            onInput: (e) => { settings.sitekey = e.target.value; }
          }),

          h('label', null, 'Secret key（仅服务端校验，绝不下发前端）'),
          h('input', {
            type: 'password',
            value: settings.secret,
            placeholder: settings.secretUnreadable ? '原密钥无法解密，请重新填写' : '例如 0x4AAAAAAAB...',
            style: 'margin-bottom:20px;',
            onInput: (e) => { settings.secret = e.target.value; }
          }),

          h('div', { style: 'display:flex; gap:12px; align-items:center;' }, [
            h('button', { class: 'btn', onClick: saveTurnstile }, '保存配置'),
            h('div', { style: 'flex:1; margin:0;' }, [msgLine(settingsMsgOk.ts, settingsMsg.ts)])
          ]),

          h('hr', { style: 'border:0;border-top:1px solid var(--border);margin:26px 0 22px;' }),

          h('h3', { style: 'margin-bottom:6px;' }, '登录失败限流'),
          h('p', { style: 'color:var(--muted);font-size:13px;margin-bottom:18px;' },
            '同一 IP + 用户名连续失败达到阈值后锁定，锁定期内即使密码正确也会拒绝登录（返回 429）。保存后约 10 秒内生效，无需重启。'),

          h('label', null, '连续失败阈值（次，1–100）'),
          numberInput(settings.maxFailures, (v) => { settings.maxFailures = v; }),

          h('label', null, '锁定时长（分钟，1–1440）'),
          numberInput(settings.lockMinutes, (v) => { settings.lockMinutes = v; }),

          h('label', null, '失败计数窗口（分钟，1–1440）'),
          numberInput(settings.windowMinutes, (v) => { settings.windowMinutes = v; }),

          h('div', { style: 'display:flex; gap:12px; align-items:center;' }, [
            h('button', { class: 'btn', onClick: saveSecurity }, '保存限流配置'),
            h('button', { class: 'btn ghost', onClick: loadSettings }, '恢复显示当前值'),
            h('div', { style: 'flex:1; margin:0;' }, [msgLine(settingsMsgOk.rl, settingsMsg.rl)])
          ])
        ]);
      }

      function numberInput(value, apply) {
        return h('input', {
          type: 'number',
          min: 1,
          step: 1,
          value: value,
          style: 'margin-bottom:16px;',
          onInput: (e) => { apply(e.target.value === '' ? '' : Number(e.target.value)); }
        });
      }

      function createModal() {
        return h('div', {
          class: 'modal-mask' + (modal.open ? ' open' : ''),
          onClick: (e) => { if (e.target === e.currentTarget) modal.open = false; }
        }, [
          h('div', { class: 'modal' }, [
            h('button', {
              class: 'close',
              title: '关闭',
              onClick: () => { modal.open = false; }
            }, '✕'),
            h('h3', null, '创建账号'),

            h('label', null, '用户名'),
            h('input', {
              value: createForm.username,
              placeholder: '3-32 位字母/数字/下划线',
              onInput: (e) => { createForm.username = e.target.value; }
            }),

            h('label', null, '设置密码'),
            h('div', { class: 'pwd-row' }, [
              h('div', null, [h('input', {
                type: 'password',
                value: createForm.password,
                placeholder: '6-64 位，可点击右侧自动生成',
                onInput: (e) => { createForm.password = e.target.value; }
              })]),
              h('button', { class: 'btn ghost', type: 'button', onClick: genPassword }, '🎲 随机生成')
            ]),

            h('label', null, '真实姓名'),
            h('input', {
              value: createForm.realName,
              placeholder: '真实姓名',
              onInput: (e) => { createForm.realName = e.target.value; }
            }),

            h('label', null, '角色'),
            h('select', {
              value: createForm.role,
              onChange: (e) => { createForm.role = e.target.value; }
            }, [
              h('option', { value: 'user' }, '用户'),
              h('option', { value: 'admin' }, '管理员')
            ]),

            h('div', { style: 'display:flex; gap:12px; align-items:center; margin-top:22px;' }, [
              h('button', { class: 'btn', onClick: createUser }, '确认创建'),
              h('button', { class: 'btn ghost', type: 'button', onClick: () => { modal.open = false; } }, '取消')
            ]),
            msgLine(createMsg.ok, createMsg.text)
          ])
        ]);
      }

      return () => {
        if (denied.value) {
          return h('div', { class: 'layout' }, [
            h('div', { class: 'card', style: 'color:var(--danger);' }, '403 · 需要管理员权限')
          ]);
        }
        return h('div', { class: 'layout' }, [
          h('aside', { class: 'side' }, [
            h('div', { class: 'card' }, [
              navItem('users', '👤 用户管理'),
              navItem('plugins', '🧩 插件管理'),
              navItem('settings', '🛡️ 安全设置')
            ])
          ]),
          h('section', { class: 'main' }, [
            tab.value === 'users'
              ? h('div', { class: 'card' }, [userTable()])
              : (tab.value === 'plugins'
                ? h('div', { class: 'card' }, [pluginTable()])
                : h('div', { class: 'card' }, [settingsPanel()])),
            createModal()
          ])
        ]);
      };
    }
  }).mount('#app');
})();
