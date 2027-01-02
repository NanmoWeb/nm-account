/* 试点负责人自助页 · Vue 3（运行时构建 + 渲染函数：不触发 CSP 的 unsafe-eval） */
(function () {
  const { createApp, h, reactive, ref, computed, onMounted } = Vue;

  function fmt(iso) {
    if (!iso) return '—';
    const d = new Date(iso);
    if (isNaN(d.getTime())) return '—';
    return d.toLocaleString('zh-CN', {
      year: 'numeric', month: '2-digit', day: '2-digit',
      hour: '2-digit', minute: '2-digit', hour12: false
    });
  }

  createApp({
    setup() {
      const state = reactive({ loaded: false, error: '', school: null, codes: [], members: [] });
      const genCount = ref(1);
      const busy = ref(false);
      const arm = reactive({ code: '', until: 0 });

      const maxGenerate = computed(() => {
        const s = state.school;
        if (!s) return 0;
        return Math.max(0, (s.quota || 0) - (s.issued || 0));
      });

      async function load() {
        const res = await fetch('/api/pilot/rep');
        if (res.status === 401) { location.href = '/login.html'; return; }
        const data = await res.json().catch(() => ({}));
        if (!res.ok) {
          state.error = data.error || '无法加载试点数据';
          state.loaded = true;
          return;
        }
        state.school = data.school || null;
        state.codes = data.codes || [];
        state.members = data.members || [];
        state.error = '';
        state.loaded = true;
      }

      async function generate() {
        if (busy.value) return;
        const count = Number(genCount.value);
        if (!Number.isInteger(count) || count < 1) {
          toast('生成数量须为正整数', false);
          return;
        }
        busy.value = true;
        try {
          const res = await fetch('/api/pilot/rep/codes', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ count })
          });
          const data = await res.json().catch(() => ({}));
          toast(data.message || data.error || (res.ok ? '已生成邀请码' : '生成失败'), res.ok);
          if (res.ok) {
            genCount.value = 1;
            await load();
          }
        } finally {
          busy.value = false;
        }
      }

      async function revoke(code) {
        if (arm.code !== code || Date.now() > arm.until) {
          arm.code = code;
          arm.until = Date.now() + 4000;
          setTimeout(() => {
            if (arm.code === code && Date.now() >= arm.until) arm.code = '';
          }, 4200);
          return;
        }
        arm.code = '';
        const res = await fetch('/api/pilot/rep/codes/' + encodeURIComponent(code), { method: 'DELETE' });
        const data = await res.json().catch(() => ({}));
        toast(data.message || data.error || (res.ok ? '邀请码已作废' : '操作失败'), res.ok);
        if (res.ok) await load();
      }

      async function copy(code) {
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
        await load();
      });

      function deniedCard() {
        return h('section', { class: 'nm-card' }, [
          h('h3', null, '无法访问'),
          h('p', { class: 'nm-sub', style: 'margin-top:6px;' }, state.error),
          h('p', { style: 'margin-top:14px;' }, [
            h('a', { class: 'nm-link-btn', href: '/profile.html' }, '返回账号中心'),
            ' · ',
            h('a', { class: 'nm-link-btn', href: '/register.html' }, '试点注册入口')
          ])
        ]);
      }

      function summaryCards() {
        const s = state.school;
        return h('div', { class: 'nm-grid' }, [
          h('section', { class: 'nm-card span-8' }, [
            h('div', { class: 'nm-card-head' }, [
              h('h3', null, s.name),
              h('span', { class: 'nm-pill' }, s.code)
            ]),
            h('div', { class: 'nm-identity-sub' }, [
              '邀请码前缀 ' + (s.prefix || '—')
                + ' · 负责人 ' + (s.rep_username || '—')
            ]),
            h('p', { class: 'nm-sub', style: 'margin-top:12px;' },
              '本校成员凭一次性邀请码注册，邀请码使用后失效。名额决定可注册人数，'
              + '也是邀请码总池上限；作废未使用的邀请码后可重新生成。')
          ]),
          h('section', { class: 'nm-card span-4' }, [
            h('div', { class: 'nm-card-head' }, [h('h3', null, '名额')]),
            h('div', { class: 'nm-stat-row' }, [h('span', null, '名额上限'), h('b', null, String(s.quota))]),
            h('div', { class: 'nm-stat-row' }, [h('span', null, '已注册'), h('b', null, String(s.used))]),
            h('div', { class: 'nm-stat-row' }, [h('span', null, '未使用邀请码'), h('b', null, String(s.unused))]),
            h('div', { class: 'nm-stat-row' }, [h('span', null, '剩余名额'), h('b', null, String(s.remaining))])
          ])
        ]);
      }

      function codesCard() {
        const room = maxGenerate.value;
        return h('section', { class: 'nm-card', style: 'margin-top:14px;' }, [
          h('div', { class: 'nm-card-head' }, [
            h('h3', null, '邀请码'),
            h('div', { class: 'pilot-gen-row' }, [
              h('input', {
                type: 'number', min: 1, max: 100,
                value: genCount.value,
                disabled: room <= 0 || busy.value,
                'aria-label': '生成数量',
                style: 'width:76px;',
                onInput: (e) => { genCount.value = e.target.value; }
              }),
              h('button', {
                class: 'nm-mini-btn',
                type: 'button',
                disabled: room <= 0 || busy.value,
                onClick: generate
              }, '生成邀请码')
            ])
          ]),
          h('p', { class: 'nm-sub', style: 'margin-bottom:8px;' },
            room > 0
              ? '当前还可生成 ' + room + ' 个邀请码。'
              : '邀请码已发满名额，如需更多请先由管理员上调名额。'),
          state.codes.length === 0
            ? h('div', { class: 'nm-empty' }, '暂无邀请码')
            : h('div', { class: 'nm-list' }, state.codes.map((c) => h('div', {
                class: 'nm-row', key: c.code
              }, [
                h('div', { class: 'nm-row-main' }, [
                  h('div', { class: 'nm-row-title' }, [
                    h('button', {
                      class: 'nm-link-btn',
                      type: 'button',
                      title: '点击复制',
                      onClick: () => copy(c.code)
                    }, c.code),
                    h('span', { class: 'nm-pill ' + (c.used_by ? 'muted' : 'ok') },
                      c.used_by ? '已使用' : '未使用'),
                    c.used_by
                      ? h('span', { class: 'nm-sub' },
                          c.used_by + (c.real_name ? '（' + c.real_name + '）' : ''))
                      : null
                  ]),
                  h('div', { class: 'nm-row-desc' }, '创建于 ' + fmt(c.created_at))
                ]),
                h('div', { class: 'nm-row-side' }, c.used_by
                  ? '使用于 ' + fmt(c.used_at)
                  : h('button', {
                      class: 'nm-link-btn',
                      type: 'button',
                      onClick: () => revoke(c.code)
                    }, arm.code === c.code ? '确认作废？' : '作废'))
              ])))
        ]);
      }

      function membersCard() {
        return h('section', { class: 'nm-card', style: 'margin-top:14px;' }, [
          h('div', { class: 'nm-card-head' }, [
            h('h3', null, '本校成员'),
            h('span', { class: 'nm-sub' }, state.members.length + ' 人')
          ]),
          state.members.length === 0
            ? h('div', { class: 'nm-empty' }, '还没有成员注册')
            : h('div', { class: 'nm-list' }, state.members.map((m) => h('div', {
                class: 'nm-row', key: m.username
              }, [
                h('div', { class: 'nm-row-main' }, [
                  h('div', { class: 'nm-row-title' }, [
                    m.username,
                    m.is_rep ? h('span', { class: 'nm-pill' }, '试点负责人') : null
                  ]),
                  h('div', { class: 'nm-row-desc' }, m.real_name || '未填写姓名')
                ]),
                h('div', { class: 'nm-row-side' }, '注册于 ' + fmt(m.created_at))
              ])))
        ]);
      }

      return () => {
        if (!state.loaded) {
          return h('div', { class: 'nm-card' }, [h('div', { class: 'nm-empty' }, '加载中…')]);
        }
        if (state.error || !state.school) {
          return deniedCard();
        }
        return h('div', null, [summaryCards(), codesCard(), membersCard()]);
      };
    }
  }).mount('#app');
})();
