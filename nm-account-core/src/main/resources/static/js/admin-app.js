/* 管理后台 · Vue 3（运行时构建 + 渲染函数：不触发 CSP 的 unsafe-eval） */
(function () {
  const { createApp, h, reactive, ref, computed, onMounted } = Vue;

  /* Lucide 线性图标（与 Ginkgo 全站一致） */
  const ICONS = {
    plus: [['path', { d: 'M12 5v14' }], ['path', { d: 'M5 12h14' }]],
    x: [['path', { d: 'M18 6 6 18' }], ['path', { d: 'M6 6l12 12' }]],
    dice: [['rect', { x: '3', y: '3', width: '18', height: '18', rx: '3' }],
      ['circle', { cx: '8.5', cy: '8.5', r: '1' }], ['circle', { cx: '15.5', cy: '8.5', r: '1' }],
      ['circle', { cx: '12', cy: '12', r: '1' }], ['circle', { cx: '8.5', cy: '15.5', r: '1' }],
      ['circle', { cx: '15.5', cy: '15.5', r: '1' }]],
    user: [['path', { d: 'M20 21v-2a4 4 0 0 0-4-4H8a4 4 0 0 0-4 4v2' }],
      ['circle', { cx: '12', cy: '7', r: '4' }]],
    package: [['path', { d: 'M21 8a2 2 0 0 0-1-1.73l-7-4a2 2 0 0 0-2 0l-7 4A2 2 0 0 0 3 8v8a2 2 0 0 0 1 1.73l7 4a2 2 0 0 0 2 0l7-4A2 2 0 0 0 21 16Z' }],
      ['path', { d: 'm3.3 7 8.7 5 8.7-5' }], ['path', { d: 'M12 22V12' }]],
    key: [['circle', { cx: '7.5', cy: '15.5', r: '5.5' }],
      ['path', { d: 'm21 2-9.6 9.6' }], ['path', { d: 'm15.5 7.5 3 3L22 7l-3-3' }]],
    shield: [['path', { d: 'M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z' }]],
    ticket: [['path', { d: 'M2 9a3 3 0 0 1 0 6v2a2 2 0 0 0 2 2h16a2 2 0 0 0 2-2v-2a3 3 0 0 1 0-6V7a2 2 0 0 0-2-2H4a2 2 0 0 0-2 2Z' }],
      ['path', { d: 'M13 5v2' }], ['path', { d: 'M13 17v2' }], ['path', { d: 'M13 11v2' }]]
  };
  const icon = (name) => h('svg', {
    class: 'ico', viewBox: '0 0 24 24', width: '16', height: '16',
    fill: 'none', stroke: 'currentColor', 'stroke-width': '1.8',
    'stroke-linecap': 'round', 'stroke-linejoin': 'round', 'aria-hidden': 'true'
  }, ICONS[name].map(([tag, props]) => h(tag, props)));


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
        provider: 'none',           // turnstile | cap | none
        sitekey: '', secret: '', secretUnreadable: false,
        capEndpoint: '', capSecret: '', capSecretUnreadable: false, capDifficulty: 3,
        maxFailures: 5, lockMinutes: 15, windowMinutes: 15
      });
      const settingsMsg = reactive({ ts: '', rl: '' });
      const settingsMsgOk = reactive({ ts: true, rl: true });

      const visible = reactive(loadColumns());

      const modal = reactive({ open: false });
      const createForm = reactive({ username: '', password: '', realName: '', studentNo: '', role: 'user' });
      const createMsg = reactive({ text: '', ok: true });
      const deleting = reactive({ id: null, until: 0 });

      /* ---- OAuth 客户端管理 ---- */
      const clients = ref([]);
      const clientMsg = ref('');
      const clientModal = reactive({ open: false });
      const clientForm = reactive({
        clientId: '', clientName: '', clientType: 'confidential',
        redirectUri: '', clientSecret: ''
      });
      const clientFormMsg = reactive({ text: '', ok: true });
      const secretModal = reactive({ open: false, clientId: '', secret: '', rotated: false });
      const armClient = reactive({ id: null, until: 0 });
      // 删除二次确认有 3 秒窗口，用 1s 心跳让按钮文案与状态同步
      const nowTick = ref(Date.now());
      setInterval(() => {
        nowTick.value = Date.now();
        if (deleting.id !== null && nowTick.value > deleting.until) deleting.id = null;
        if (armClient.id !== null && nowTick.value > armClient.until) armClient.id = null;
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
        // 新键优先，旧键（turnstile.*）兜底，便于 1.x 升级
        const provider = data['captcha.provider']
          || ((data['turnstile.sitekey'] || '') ? 'turnstile' : 'none');
        settings.provider = ['turnstile', 'cap'].includes(provider) ? provider : 'none';

        settings.sitekey = data['captcha.turnstile.sitekey'] ?? data['turnstile.sitekey'] ?? '';
        const secret = data['captcha.turnstile.secret'] ?? data['turnstile.secret'] ?? '';
        settings.secretUnreadable = secret === '!decrypt-failed!';
        settings.secret = settings.secretUnreadable ? '' : secret;

        settings.capEndpoint = data['captcha.cap.endpoint'] || '';
        const capSecret = data['captcha.cap.secret'] || '';
        settings.capSecretUnreadable = capSecret === '!decrypt-failed!';
        settings.capSecret = settings.capSecretUnreadable ? '' : capSecret;
        settings.capDifficulty = Number(data['captcha.cap.difficulty'] || 3);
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
        createForm.studentNo = '';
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
        const studentNo = createForm.studentNo.trim();
        if (studentNo && !/^\d{8}$/.test(studentNo)) {
          createMsg.text = '学号需为 8 位数字（届数+班级+序号）';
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
            studentNo: createForm.studentNo.trim(),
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

      async function saveCaptcha() {
        const payload = { 'captcha.provider': settings.provider };

        if (settings.provider === 'turnstile') {
          if (!settings.sitekey.trim()) {
            return flashSettings('ts', '请填写 Site key（留空即关闭验证请选「关闭」）', false);
          }
          if (settings.secretUnreadable && !settings.secret.trim()) {
            return flashSettings('ts', '原 Secret key 无法解密，请输入新的 Secret key 后再保存', false);
          }
          if (!settings.secretUnreadable && !settings.secret.trim()) {
            return flashSettings('ts', '请填写 Secret key', false);
          }
          payload['captcha.turnstile.sitekey'] = settings.sitekey.trim();
          if (settings.secret.trim()) {
            payload['captcha.turnstile.secret'] = settings.secret.trim();
          }
        } else if (settings.provider === 'cap') {
          const endpoint = settings.capEndpoint.trim();
          // 留空 = 内置模式（本站自己签发挑战、自己校验令牌），无需任何外部服务
          if (endpoint && !/^(https?:\/\/|\/)/.test(endpoint)) {
            return flashSettings('ts', 'Cap 服务地址需为 http(s):// 或 / 开头的同源路径；留空即使用内置挑战', false);
          }
          if (endpoint && settings.capSecretUnreadable && !settings.capSecret.trim()) {
            return flashSettings('ts', '原 Cap 密钥无法解密，请重新填写后再保存', false);
          }
          if (endpoint && !settings.capSecret.trim()) {
            return flashSettings('ts', '外部 Cap 服务需要填写密钥；若用内置模式请清空服务地址', false);
          }
          const difficulty = Number(settings.capDifficulty);
          if (!Number.isInteger(difficulty) || difficulty < 1 || difficulty > 6) {
            return flashSettings('ts', '难度需为 1–6 的整数', false);
          }
          payload['captcha.cap.endpoint'] = endpoint ? (endpoint.endsWith('/') ? endpoint : endpoint + '/') : '';
          payload['captcha.cap.difficulty'] = String(difficulty);
          if (settings.capSecret.trim()) {
            payload['captcha.cap.secret'] = settings.capSecret.trim();
          }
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

      async function loadClients() {
        const res = await fetch('/api/admin/oauth-clients');
        if (!res.ok) {
          const data = await res.json().catch(() => ({}));
          clients.value = [];
          clientMsg.value = data.error || '加载失败';
          return;
        }
        clientMsg.value = '';
        clients.value = await res.json();
      }

      function openClientModal() {
        clientForm.clientId = '';
        clientForm.clientName = '';
        clientForm.clientType = 'confidential';
        clientForm.redirectUri = '';
        clientForm.clientSecret = '';
        clientFormMsg.text = '';
        clientModal.open = true;
      }

      async function createClient() {
        const body = new URLSearchParams({
          clientId: clientForm.clientId.trim(),
          clientName: clientForm.clientName.trim(),
          clientType: clientForm.clientType,
          redirectUri: clientForm.redirectUri.trim(),
          clientSecret: clientForm.clientSecret.trim()
        });
        const res = await fetch('/api/admin/oauth-clients', {
          method: 'POST',
          headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
          body: body.toString()
        });
        const data = await res.json().catch(() => ({}));
        if (!res.ok) {
          clientFormMsg.text = data.error || '创建失败';
          clientFormMsg.ok = false;
          return;
        }
        clientModal.open = false;
        loadClients();
        if (data.secret) {
          secretModal.clientId = data.client_id;
          secretModal.secret = data.secret;
          secretModal.rotated = false;
          secretModal.open = true;
        } else {
          toast('应用已创建（公共客户端无密钥）');
        }
      }

      async function rotateSecret(clientId) {
        const res = await fetch('/api/admin/oauth-clients/' + encodeURIComponent(clientId) + '/secret', {
          method: 'POST'
        });
        const data = await res.json().catch(() => ({}));
        if (!res.ok) {
          toast(data.error || '重置失败', false);
          return;
        }
        loadClients();
        secretModal.clientId = data.client_id;
        secretModal.secret = data.secret;
        secretModal.rotated = true;
        secretModal.open = true;
      }

      async function removeClient(client) {
        if (armClient.id !== client.client_id || Date.now() > armClient.until) {
          armClient.id = client.client_id;
          armClient.until = Date.now() + 3000;
          toast('再次点击「确认删除」才会删除应用 ' + client.client_id, false);
          return;
        }
        armClient.id = null;
        const res = await fetch('/api/admin/oauth-clients/' + encodeURIComponent(client.client_id), {
          method: 'DELETE'
        });
        const data = await res.json().catch(() => ({}));
        toast(res.ok ? '已删除' : (data.error || '删除失败'), res.ok);
        if (res.ok) loadClients();
      }

      async function copySecret() {
        const text = secretModal.secret;
        try {
          await navigator.clipboard.writeText(text);
          toast('密钥已复制到剪贴板');
        } catch (e) {
          toast('复制失败，请手动选择文本复制', false);
        }
      }

      /* ---- 外校试点：学校 / 名额 / 邀请码 ---- */
      const pilot = reactive({
        schools: [], codes: [], error: '',
        create: { code: '', name: '', prefix: '', quota: 10, repUsername: '' },
        edit: { code: '', quota: 10, repUsername: '' },
        gen: { schoolCode: '', count: 1 }
      });
      const pilotArm = reactive({ code: '', until: 0 });

      function syncPilotSelections() {
        const list = pilot.schools || [];
        if (!list.some((s) => s.code === pilot.edit.code)) {
          pilot.edit.code = list.length ? list[0].code : '';
        }
        const sel = list.find((s) => s.code === pilot.edit.code);
        pilot.edit.quota = sel ? sel.quota : 10;
        pilot.edit.repUsername = sel ? (sel.rep_username || '') : '';
        if (!list.some((s) => s.code === pilot.gen.schoolCode)) {
          pilot.gen.schoolCode = list.length ? list[0].code : '';
        }
      }
      async function loadPilot() {
        try {
          const res = await fetch('/api/admin/pilot');
          if (!res.ok) return;
          const data = await res.json();
          pilot.schools = data.schools || [];
          pilot.codes = data.codes || [];
          pilot.error = '';
          syncPilotSelections();
        } catch (e) { /* 试点未开放 */ }
      }
      function onEditSchoolChange(e) {
        pilot.edit.code = e.target.value;
        const sel = pilot.schools.find((s) => s.code === pilot.edit.code);
        pilot.edit.quota = sel ? sel.quota : 10;
        pilot.edit.repUsername = sel ? (sel.rep_username || '') : '';
      }
      async function savePilotSchool() {
        if (!pilot.edit.code) return;
        const quota = Number(pilot.edit.quota);
        if (!Number.isInteger(quota) || quota < 1) { toast('名额须为正整数', false); return; }
        const res = await fetch('/api/admin/pilot/schools/' + encodeURIComponent(pilot.edit.code), {
          method: 'PATCH',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ quota, repUsername: pilot.edit.repUsername.trim() })
        });
        const data = await res.json().catch(() => ({}));
        toast(data.message || data.error || (res.ok ? '已保存' : '保存失败'), res.ok);
        if (res.ok) loadPilot();
      }
      async function createPilotSchool() {
        const quota = Number(pilot.create.quota);
        if (!pilot.create.code.trim() || !pilot.create.name.trim()) {
          toast('请填写学校代码与名称', false); return;
        }
        if (!Number.isInteger(quota) || quota < 1) { toast('名额须为正整数', false); return; }
        const res = await fetch('/api/admin/pilot/schools', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({
            code: pilot.create.code.trim(),
            name: pilot.create.name.trim(),
            prefix: pilot.create.prefix.trim(),
            quota,
            repUsername: pilot.create.repUsername.trim()
          })
        });
        const data = await res.json().catch(() => ({}));
        toast(data.message || data.error || (res.ok ? '学校已创建' : '创建失败'), res.ok);
        if (res.ok) {
          pilot.create.code = ''; pilot.create.name = ''; pilot.create.prefix = '';
          pilot.create.quota = 10; pilot.create.repUsername = '';
          loadPilot();
        }
      }
      async function generatePilotCodes() {
        const count = Number(pilot.gen.count);
        if (!pilot.gen.schoolCode) { toast('请选择学校', false); return; }
        if (!Number.isInteger(count) || count < 1) { toast('生成数量须为正整数', false); return; }
        const res = await fetch('/api/admin/pilot/codes', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ schoolCode: pilot.gen.schoolCode, count })
        });
        const data = await res.json().catch(() => ({}));
        toast(data.message || data.error || (res.ok ? '已生成' : '生成失败'), res.ok);
        if (res.ok) loadPilot();
      }
      async function revokePilotCode(code) {
        if (pilotArm.code !== code || Date.now() > pilotArm.until) {
          pilotArm.code = code;
          pilotArm.until = Date.now() + 4000;
          setTimeout(() => { if (pilotArm.code === code && Date.now() >= pilotArm.until) pilotArm.code = ''; }, 4200);
          return;
        }
        pilotArm.code = '';
        const res = await fetch('/api/admin/pilot/codes/' + encodeURIComponent(code), { method: 'DELETE' });
        const data = await res.json().catch(() => ({}));
        toast(data.message || data.error || (res.ok ? '邀请码已作废' : '操作失败'), res.ok);
        if (res.ok) loadPilot();
      }
      async function copyCode(code) {
        try {
          await navigator.clipboard.writeText(code);
          toast('邀请码已复制');
        } catch (e) {
          toast('复制失败，请手动选择文本复制', false);
        }
      }

      onMounted(async () => {
        const me = await fetchMe();
        if (!me) { location.href = '/login.html'; return; }
        initNavbar();
        if (me.role !== 'admin') { denied.value = true; return; }
        loadUsers();
        loadPlugins();
        loadClients();
        loadSettings();
        loadPilot();
      });

      /* ---------- 视图 ---------- */

      const navItem = (key, label, iconName) => h('a', {
        class: tab.value === key ? 'active' : '',
        href: 'javascript:void(0)',
        onClick: () => { tab.value = key; }
      }, [iconName ? icon(iconName) : null, label]);

      const msgLine = (state, text) => h('div', {
        class: 'msg ' + (state ? 'ok' : 'err'),
        style: text ? 'display:block' : 'display:none'
      }, text);

      function userTable() {
        const cols = shownColumns.value;
        return h('div', [
          h('div', { class: 'table-head' }, [
            h('h3', null, '用户管理'),
            h('button', { class: 'btn', onClick: openCreate }, [icon('plus'), ' 创建账号'])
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
            }, u.role === 'admin' ? '管理员' : '学生')]);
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
              h('td', null, [h('span', { class: 'badge ' + (p.status === 'failed' ? 'err' : 'ok') },
                p.status === 'failed' ? '加载失败' : '运行中')])
            ])))
          ]),
          h('p', { style: 'color:var(--muted);font-size:13px;margin-top:14px;' },
            '插件通过 SPI 机制在启动时自动装载，路由与扩展点统一注册到宿主。')
        ]);
      }

      function settingsPanel() {
        return h('div', [
          h('h3', { style: 'margin-bottom:6px;' }, '人机验证'),
          h('p', { style: 'color:var(--muted);font-size:13px;margin-bottom:18px;' },
            '注册页的人机验证支持两种提供方：Cloudflare Turnstile，或内置 Cap（仅内联核心库，无需部署 Cap 服务端）。'
            + '选择「关闭」即不启用验证。内置 Cap 刻意不支持无头/自动化环境：无法运行 Worker 或 WebAssembly 的浏览器'
            + '只会收到提示，不会放行。'),

          h('label', { for: 'captcha-provider' }, '提供方'),
          h('select', {
            id: 'captcha-provider',
            value: settings.provider,
            style: 'margin-bottom:18px;',
            onChange: (e) => { settings.provider = e.target.value; flashSettings('ts', '', false); }
          }, [
            h('option', { value: 'none' }, '关闭'),
            h('option', { value: 'turnstile' }, 'Cloudflare Turnstile'),
            h('option', { value: 'cap' }, 'Cap（自托管）')
          ]),

          settings.provider === 'turnstile' ? [
            h('label', { key: 'lbl-sitekey' }, 'Site key（公开，用于前端渲染组件）'),
            h('input', {
              key: 'in-sitekey',
              value: settings.sitekey,
              placeholder: '例如 0x4AAAAAAAB...',
              style: 'margin-bottom:16px;',
              onInput: (e) => { settings.sitekey = e.target.value; }
            }),
            h('label', { key: 'lbl-secret' }, 'Secret key（仅服务端校验，绝不下发前端）'),
            h('input', {
              key: 'in-secret',
              type: 'password',
              value: settings.secret,
              placeholder: settings.secretUnreadable ? '原密钥无法解密，请重新填写' : '例如 0x4AAAAAAAB...',
              style: 'margin-bottom:20px;',
              onInput: (e) => { settings.secret = e.target.value; }
            })
          ] : null,

          settings.provider === 'cap' ? [
            h('label', { key: 'lbl-cap-endpoint' }, 'Cap 服务地址（留空即使用本站内置挑战，推荐）'),
            h('input', {
              key: 'in-cap-endpoint',
              value: settings.capEndpoint,
              placeholder: '留空 = 内置模式；如需接入外部 Cap 实例可填 /cap/AbCd1234/',
              style: 'margin-bottom:6px;',
              onInput: (e) => { settings.capEndpoint = e.target.value; }
            }),
            h('p', { key: 'hint-cap', style: 'color:var(--muted);font-size:12px;margin:0 0 16px;' },
              '内置模式：页面只加载 Cap 的核心库（含 wasm PoW），挑战签发、兑换与令牌校验全部由本站完成，'
              + '不需部署 Cap 服务端，也不需要 siteverify 外呼；挑战 10 分钟失效，令牌 20 分钟有效且只能使用一次。'
              + '填写外部地址则改走该地址的 Cap 实例校验（受 CSP 限制，跨域地址会被浏览器拦截）。'),
            h('label', { key: 'lbl-cap-difficulty' }, '验证难度'),
            h('select', {
              key: 'in-cap-difficulty',
              id: 'cap-difficulty',
              value: String(settings.capDifficulty),
              style: 'margin-bottom:6px;',
              onChange: (e) => { settings.capDifficulty = Number(e.target.value); }
            }, [
              h('option', { value: '1' }, '1 · 极轻（约 16 次哈希/题，仅演示用）'),
              h('option', { value: '2' }, '2 · 轻（约 256 次/题）'),
              h('option', { value: '3' }, '3 · 标准（默认，约 4 千次/题）'),
              h('option', { value: '4' }, '4 · 较难（约 6.5 万次/题，低端机略慢）'),
              h('option', { value: '5' }, '5 · 困难（约 100 万次/题，谨慎使用）'),
              h('option', { value: '6' }, '6 · 极难（约 1600 万次/题，可能触发超时）')
            ]),
            h('p', { key: 'hint-cap-difficulty', style: 'color:var(--muted);font-size:12px;margin:0 0 16px;' },
              '难度 d 表示目标前缀有 d 个十六进制位：平均需要 16^d 次 SHA-256 才能解出一题，'
              + '页面一次下发 50 题。数值越大越抗刷，但老设备点名时间越长（浏览器内实现，不占服务器 CPU）。'),
            h('label', { key: 'lbl-cap-secret' }, 'Cap 密钥（仅外部模式需要，内置模式留空即可）'),
            h('input', {
              key: 'in-cap-secret',
              type: 'password',
              value: settings.capSecret,
              placeholder: settings.capSecretUnreadable ? '原密钥无法解密，请重新填写' : '内置模式无需填写',
              style: 'margin-bottom:20px;',
              onInput: (e) => { settings.capSecret = e.target.value; }
            })
          ] : null,

          h('div', { style: 'display:flex; gap:12px; align-items:center;' }, [
            h('button', { class: 'btn', onClick: saveCaptcha }, '保存配置'),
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

      function clientTable() {
        return h('div', [
          h('div', { class: 'table-head' }, [
            h('h3', null, 'OAuth 应用'),
            h('button', { class: 'btn', onClick: openClientModal }, [icon('plus'), ' 新建应用'])
          ]),
          h('p', { style: 'color:var(--muted);font-size:13px;margin:-4px 0 16px;' },
            '这些应用可以让用户用 NM Account 登录。客户端密钥只在创建或重置时显示一次，请立即保存。'),
          h('table', null, [
            h('thead', null, [h('tr', null,
              ['客户端 ID', '名称', '类型', '回调地址', '密钥', '操作'].map((t) => h('th', { key: t }, t)))]),
            h('tbody', null, clients.value.length === 0
              ? [h('tr', null, [h('td', {
                  colspan: 6,
                  style: 'color:var(--danger)'
                }, clientMsg.value || '暂无应用')])]
              : clients.value.map((c) => h('tr', { key: c.client_id }, [
                  h('td', null, [h('code', null, c.client_id)]),
                  h('td', null, c.client_name || '-'),
                  h('td', null, c.client_type === 'public' ? '公共（PKCE）' : '机密'),
                  h('td', { style: 'max-width:260px;word-break:break-all;font-size:12.5px;' },
                    c.redirect_uri),
                  h('td', null, c.has_secret ? '已设置' : '—'),
                  h('td', null, [
                    c.has_secret
                      ? h('button', {
                          class: 'btn ghost small',
                          style: 'margin-right:8px;',
                          onClick: () => rotateSecret(c.client_id)
                        }, '重置密钥')
                      : null,
                    h('button', {
                      class: 'btn danger small',
                      onClick: () => removeClient(c)
                    }, armClient.id === c.client_id && nowTick.value <= armClient.until
                        ? '确认删除' : '删除')
                  ])
                ])))
          ])
        ]);
      }

      function clientCreateModal() {
        const isPublic = clientForm.clientType === 'public';
        return h('div', {
          id: 'client-modal',
          class: 'modal-mask' + (clientModal.open ? ' open' : ''),
          onClick: (e) => { if (e.target === e.currentTarget) clientModal.open = false; }
        }, [
          h('div', { class: 'modal' }, [
            h('button', { class: 'close', title: '关闭', onClick: () => { clientModal.open = false; } }, icon('x')),
            h('h3', null, '新建 OAuth 应用'),

            h('label', { for: 'client-id' }, '客户端 ID'),
            h('input', {
              id: 'client-id',
              value: clientForm.clientId,
              placeholder: '例如 my-app（2-64 位字母/数字/._-）',
              onInput: (e) => { clientForm.clientId = e.target.value; }
            }),

            h('label', { for: 'client-name' }, '名称（授权页展示，可留空）'),
            h('input', {
              id: 'client-name',
              value: clientForm.clientName,
              placeholder: '例如 我的博客',
              onInput: (e) => { clientForm.clientName = e.target.value; }
            }),

            h('label', { for: 'client-type' }, '类型'),
            h('select', {
              id: 'client-type',
              value: clientForm.clientType,
              onChange: (e) => { clientForm.clientType = e.target.value; }
            }, [
              h('option', { value: 'confidential' }, '机密（有密钥，服务端应用）'),
              h('option', { value: 'public' }, '公共（无密钥，必须 PKCE）')
            ]),

            h('label', { for: 'client-redirect' }, '回调地址'),
            h('input', {
              id: 'client-redirect',
              value: clientForm.redirectUri,
              placeholder: 'https://example.com/callback，多个用英文逗号分隔',
              onInput: (e) => { clientForm.redirectUri = e.target.value; }
            }),

            isPublic ? null : [
              h('label', { key: 'secret-label', for: 'client-secret' }, '客户端密钥（留空自动生成 32 位）'),
              h('input', {
                key: 'secret-input',
                id: 'client-secret',
                value: clientForm.clientSecret,
                placeholder: '留空则自动生成，创建后只显示一次',
                onInput: (e) => { clientForm.clientSecret = e.target.value; }
              })
            ],

            h('div', { style: 'display:flex; gap:12px; align-items:center; margin-top:22px;' }, [
              h('button', { class: 'btn', onClick: createClient }, '创建'),
              h('button', { class: 'btn ghost', type: 'button', onClick: () => { clientModal.open = false; } }, '取消')
            ]),
            msgLine(clientFormMsg.ok, clientFormMsg.text)
          ])
        ]);
      }

      function secretModalView() {
        return h('div', {
          id: 'secret-modal',
          class: 'modal-mask' + (secretModal.open ? ' open' : ''),
          onClick: (e) => { if (e.target === e.currentTarget) secretModal.open = false; }
        }, [
          h('div', { class: 'modal' }, [
            h('h3', null, secretModal.rotated ? '新密钥已生成' : '应用已创建'),
            h('p', { style: 'color:var(--muted);font-size:13px;margin-bottom:14px;' },
              secretModal.rotated
                ? '旧密钥立即失效，请把新密钥更新到应用配置中。'
                : '请立即保存该密钥，关闭后无法再次查看。'),
            h('label', { for: 'secret-client-id' }, '客户端 ID'),
            h('input', { id: 'secret-client-id', value: secretModal.clientId, readonly: true }),
            h('label', { for: 'secret-value' }, '客户端密钥'),
            h('input', { id: 'secret-value', value: secretModal.secret, readonly: true,
              onFocus: (e) => e.target.select() }),
            h('div', { style: 'display:flex; gap:12px; margin-top:22px;' }, [
              h('button', { class: 'btn', onClick: copySecret }, '复制密钥'),
              h('button', { class: 'btn ghost', type: 'button', onClick: () => { secretModal.open = false; } }, '我已保存')
            ])
          ])
        ]);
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
            }, icon('x')),
            h('h3', null, '创建账号'),

            h('label', { for: 'create-username' }, '用户名'),
            h('input', {
              id: 'create-username',
              value: createForm.username,
              placeholder: '3-32 位字母/数字/下划线',
              onInput: (e) => { createForm.username = e.target.value; }
            }),

            h('label', { for: 'create-password' }, '设置密码'),
            h('div', { class: 'pwd-row' }, [
              h('div', null, [h('input', {
                id: 'create-password',
                type: 'password',
                value: createForm.password,
                placeholder: '6-64 位，可点击右侧自动生成',
                onInput: (e) => { createForm.password = e.target.value; }
              })]),
              h('button', { class: 'btn ghost', type: 'button', onClick: genPassword }, [icon('dice'), ' 随机生成'])
            ]),

            h('label', { for: 'create-realname' }, '真实姓名'),
            h('input', {
              id: 'create-realname',
              value: createForm.realName,
              placeholder: '真实姓名',
              onInput: (e) => { createForm.realName = e.target.value; }
            }),

            h('label', { for: 'create-studentno' }, '学号（可选，8 位：届数+班级+序号）'),
            h('input', {
              id: 'create-studentno',
              value: createForm.studentNo,
              placeholder: '例如 20290101；与姓名一起做唯一性校验',
              onInput: (e) => { createForm.studentNo = e.target.value; }
            }),

            h('label', { for: 'create-role' }, '角色'),
            h('select', {
              id: 'create-role',
              value: createForm.role,
              onChange: (e) => { createForm.role = e.target.value; }
            }, [
              h('option', { value: 'user' }, '学生'),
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

      function pilotPanel() {
        const schools = pilot.schools || [];
        const codes = pilot.codes || [];
        const genSchool = schools.find((s) => s.code === pilot.gen.schoolCode);
        const genRoom = genSchool ? Math.max(0, genSchool.quota - genSchool.issued) : 0;
        return h('div', [
          h('div', { class: 'table-head' }, [h('h3', null, '试点学校')]),
          pilot.error ? h('p', { style: 'color:var(--danger);font-size:13px;' }, pilot.error) : null,
          h('table', null, [
            h('thead', null, [h('tr', null, [
              h('th', null, '学校'), h('th', null, '代码'), h('th', null, '前缀'), h('th', null, '负责人'),
              h('th', null, '已用 / 名额'), h('th', null, '未用码')
            ])]),
            h('tbody', null, schools.length === 0
              ? [h('tr', null, [h('td', { colspan: 6 }, '当前未开放试点')])]
              : schools.map((s) => h('tr', { key: s.code }, [
                  h('td', null, s.name),
                  h('td', null, s.code),
                  h('td', null, s.prefix || '—'),
                  h('td', null, s.rep_username || '—'),
                  h('td', null, s.used + ' / ' + s.quota),
                  h('td', null, s.unused == null ? '—' : String(s.unused))
                ])))
          ]),

          schools.length ? h('div', { style: 'margin-top:22px;' }, [
            h('label', { for: 'pilot-edit-school' }, '调整名额与负责人'),
            h('div', { class: 'pilot-form-row' }, [
              h('select', {
                id: 'pilot-edit-school',
                value: pilot.edit.code,
                onChange: onEditSchoolChange
              }, schools.map((s) => h('option', { key: s.code, value: s.code }, s.name + '（' + s.code + '）'))),
              h('input', {
                type: 'number', min: 1, max: 200,
                value: pilot.edit.quota,
                placeholder: '名额',
                style: 'max-width:110px;',
                onInput: (e) => { pilot.edit.quota = e.target.value; }
              }),
              h('input', {
                value: pilot.edit.repUsername,
                placeholder: '负责人用户名（留空即清空）',
                onInput: (e) => { pilot.edit.repUsername = e.target.value; }
              }),
              h('button', { class: 'btn', type: 'button', onClick: savePilotSchool }, '保存')
            ]),
            h('p', { class: 'pilot-hint' },
              '名额是该校可注册人数上限，也是邀请码总池上限；下调名额不能低于已发放或已使用的数量。'
              + '负责人可提前登记，该用户名注册时自动带负责人标识。'),

            h('label', { for: 'pilot-gen-school', style: 'margin-top:18px;' }, '生成邀请码'),
            h('div', { class: 'pilot-form-row' }, [
              h('select', {
                id: 'pilot-gen-school',
                value: pilot.gen.schoolCode,
                onChange: (e) => { pilot.gen.schoolCode = e.target.value; }
              }, schools.map((s) => h('option', { key: s.code, value: s.code },
                s.name + '（还可生成 ' + Math.max(0, s.quota - s.issued) + ' 个）'))),
              h('input', {
                type: 'number', min: 1, max: 100,
                value: pilot.gen.count,
                placeholder: '数量',
                style: 'max-width:110px;',
                onInput: (e) => { pilot.gen.count = e.target.value; }
              }),
              h('button', { class: 'btn', type: 'button', onClick: generatePilotCodes }, '生成')
            ]),
            h('p', { class: 'pilot-hint' },
              genRoom > 0
                ? '当前学校还可生成 ' + genRoom + ' 个邀请码。'
                : '当前学校邀请码已发满名额，如需更多请先上调名额。')
          ]) : null,

          h('div', { class: 'table-head', style: 'margin-top:26px;' }, [
            h('h3', null, '新增学校')
          ]),
          h('div', { class: 'pilot-form-row' }, [
            h('input', {
              value: pilot.create.code,
              placeholder: '学校代码（如 hsefz）',
              onInput: (e) => { pilot.create.code = e.target.value; }
            }),
            h('input', {
              value: pilot.create.name,
              placeholder: '学校名称',
              onInput: (e) => { pilot.create.name = e.target.value; }
            }),
            h('input', {
              value: pilot.create.prefix,
              maxlength: 2,
              placeholder: '前缀（2 位字母）',
              style: 'max-width:150px;',
              onInput: (e) => { pilot.create.prefix = e.target.value.toUpperCase(); }
            }),
            h('input', {
              type: 'number', min: 1, max: 200,
              value: pilot.create.quota,
              placeholder: '名额',
              style: 'max-width:110px;',
              onInput: (e) => { pilot.create.quota = e.target.value; }
            }),
            h('input', {
              value: pilot.create.repUsername,
              placeholder: '负责人（可选）',
              onInput: (e) => { pilot.create.repUsername = e.target.value; }
            }),
            h('button', { class: 'btn', type: 'button', onClick: createPilotSchool }, '创建并发放邀请码')
          ]),
          h('p', { class: 'pilot-hint' },
            '创建时按名额一次性生成对应数量的邀请码；前缀留空则取学校代码前两位字母。'),

          h('div', { class: 'table-head', style: 'margin-top:26px;' }, [
            h('h3', null, '邀请码')
          ]),
          h('table', null, [
            h('thead', null, [h('tr', null, [
              h('th', null, '邀请码'), h('th', null, '学校'), h('th', null, '状态'),
              h('th', null, '使用者'), h('th', null, '使用时间'), h('th', null, '操作')
            ])]),
            h('tbody', null, codes.map((c) => h('tr', { key: c.code }, [
              h('td', null, h('button', {
                class: 'btn ghost small',
                type: 'button',
                title: '点击复制',
                onClick: () => copyCode(c.code)
              }, c.code)),
              h('td', null, c.school_code),
              h('td', null, c.used_by ? '已使用' : '未使用'),
              h('td', null, c.used_by ? (c.used_by + (c.real_name ? '（' + c.real_name + '）' : '')) : '—'),
              h('td', null, c.used_at ? String(c.used_at).slice(0, 16).replace('T', ' ') : '—'),
              h('td', null, c.used_by
                ? '—'
                : h('button', {
                    class: 'btn ghost small',
                    type: 'button',
                    onClick: () => revokePilotCode(c.code)
                  }, pilotArm.code === c.code ? '确认作废？' : '作废'))
            ])))
          ])
        ]);
      }

      const mainPanel = () => {
        switch (tab.value) {
          case 'users': return h('div', { class: 'card' }, [userTable()]);
          case 'plugins': return h('div', { class: 'card' }, [pluginTable()]);
          case 'clients': return h('div', { class: 'card' }, [clientTable()]);
          case 'pilot': return h('div', { class: 'card' }, [pilotPanel()]);
          default: return h('div', { class: 'card' }, [settingsPanel()]);
        }
      };

      return () => {
        if (denied.value) {
          return h('div', { class: 'layout' }, [
            h('div', { class: 'card', style: 'color:var(--danger);' }, '403 · 需要管理员权限')
          ]);
        }
        return h('div', { class: 'layout' }, [
          h('aside', { class: 'side' }, [
            h('div', { class: 'card' }, [
              navItem('users', '用户管理', 'user'),
              navItem('plugins', '插件管理', 'package'),
              navItem('clients', 'OAuth 应用', 'key'),
              navItem('pilot', '试点名额', 'ticket'),
              navItem('settings', '安全设置', 'shield')
            ])
          ]),
          h('section', { class: 'main' }, [
            mainPanel(),
            createModal(),
            clientCreateModal(),
            secretModalView()
          ])
        ]);
      };
    }
  }).mount('#app');
})();
