/* 查询审批状态页 · Vue 3（运行时构建 + 渲染函数：不触发 CSP 的 unsafe-eval） */
(function () {
  const { createApp, h, reactive } = Vue;

  createApp({
    setup() {
      const code = reactive({ value: '' });
      const result = reactive({ show: false, found: false, status: '', statusText: '', message: '', submittedAt: '' });
      const msg = reactive({ show: false, ok: false, text: '' });
      const busy = reactive({ value: false });

      const flash = (text, ok) => { msg.text = text; msg.ok = ok; msg.show = true; };
      const hide = () => { msg.show = false; };

      function formatTime(iso) {
        if (!iso) return '';
        const d = new Date(iso);
        if (isNaN(d.getTime())) return '';
        const p = n => String(n).padStart(2, '0');
        return d.getFullYear() + '-' + p(d.getMonth() + 1) + '-' + p(d.getDate())
          + ' ' + p(d.getHours()) + ':' + p(d.getMinutes());
      }

      async function query() {
        hide();
        result.show = false;
        const c = code.value.trim();
        if (!c) return flash('请输入注册申请 ID', false);
        busy.value = true;
        try {
          const res = await fetch('/api/registration/status?code=' + encodeURIComponent(c));
          const data = await res.json().catch(() => ({ found: false, message: '查询失败，请稍后重试' }));
          if (!data.found) {
            return flash(data.message || '未查询到对应的申请记录', false);
          }
          result.found = true;
          result.status = data.status;
          result.statusText = data.statusText || '';
          result.message = data.message || '';
          result.submittedAt = formatTime(data.submittedAt);
          result.show = true;
        } catch (e) {
          flash('网络异常，请稍后重试', false);
        } finally {
          busy.value = false;
        }
      }

      return () => h('div', { class: 'auth-card status-card' }, [
        h('h1', { class: 'auth-title' }, '查询审批状态'),
        h('p', { class: 'auth-sub' }, '凭注册申请 ID 查询你的注册申请审核进度'),

        h('form', { onSubmit: (e) => { e.preventDefault(); query(); } }, [
          h('label', null, '注册申请 ID'),
          h('input', {
            value: code.value,
            placeholder: '请输入注册申请 ID',
            autocomplete: 'off',
            onInput: (e) => { code.value = e.target.value; hide(); }
          }),
          h('button', { class: 'btn', type: 'submit', disabled: busy.value },
            busy.value ? '查询中…' : '查询审批状态')
        ]),

        h('div', {
          class: 'msg ' + (msg.ok ? 'ok' : 'err'),
          style: msg.show ? 'display:block' : 'display:none'
        }, msg.text),

        result.show ? h('div', { class: 'result' }, [
          h('div', { class: 'row' }, [
            h('span', { class: 'k' }, '注册申请 ID'),
            h('span', null, code.value.trim())
          ]),
          h('div', { class: 'row' }, [
            h('span', { class: 'k' }, '提交时间'),
            h('span', null, result.submittedAt || '-')
          ]),
          h('div', { class: 'row' }, [
            h('span', { class: 'k' }, '审核状态'),
            h('span', { class: 'state ' + result.status }, result.statusText)
          ]),
          h('div', { class: 'tip' }, result.message)
        ]) : null,

        h('div', { class: 'alt' }, [
          '没有账号？',
          h('a', { href: '/register.html' }, '立即注册')
        ])
      ]);
    }
  }).mount('#app');
})();
