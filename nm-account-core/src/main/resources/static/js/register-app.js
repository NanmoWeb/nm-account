/* 注册页 · Vue 3（运行时构建 + 渲染函数：不触发 CSP 的 unsafe-eval） */
(function () {
  const { createApp, h, reactive, ref, onMounted, nextTick } = Vue;

  const CARD_TYPES = [
    { value: 'student', label: '学籍号' },
    { value: 'library', label: '借书证号' }
  ];

  createApp({
    setup() {
      const form = reactive({
        username: '', password: '', realName: '',
        cardType: 'student', gender: '', cardNumber: ''
      });
      const msg = reactive({ show: false, ok: false, text: '' });
      const captchaReady = ref(false);
      const captchaBox = ref(null);
      let sitekey = '';
      let widgetId = null;

      const flash = (text, ok) => { msg.text = text; msg.ok = ok; msg.show = true; };
      const hide = () => { msg.show = false; };

      function renderWidget() {
        if (!window.turnstile || !sitekey || !captchaBox.value || widgetId !== null) return;
        widgetId = window.turnstile.render(captchaBox.value, { sitekey: sitekey });
      }

      onMounted(async () => {
        try {
          const res = await fetch('/api/turnstile/sitekey');
          const cfg = await res.json();
          if (!cfg.enabled || !cfg.sitekey) return;
          sitekey = cfg.sitekey;
          captchaReady.value = true;
          await nextTick();
          if (window.turnstile) {
            renderWidget();
            return;
          }
          const script = document.createElement('script');
          script.src = 'https://challenges.cloudflare.com/turnstile/v0/api.js?render=explicit';
          script.async = true;
          script.defer = true;
          script.onload = renderWidget;
          document.head.appendChild(script);
        } catch (e) { /* 未配置或网络异常：保持不启用 */ }
      });

      async function submit() {
        if (!/^[A-Za-z0-9_]{3,32}$/.test(form.username)) {
          return flash('用户名须为 3-32 位字母、数字或下划线', false);
        }
        if (form.password.length < 6 || form.password.length > 64) {
          return flash('密码长度须为 6-64 位', false);
        }
        if (!form.realName.trim()) {
          return flash('请填写真实姓名', false);
        }
        if (form.cardType === 'student' && !form.gender) {
          return flash('请选择性别', false);
        }
        if (!form.cardNumber.trim()) {
          return flash(form.cardType === 'student' ? '请输入学籍号后六位' : '请输入借书证号', false);
        }

        let turnstileToken = '';
        if (captchaReady.value) {
          turnstileToken = window.turnstile ? window.turnstile.getResponse(widgetId) : '';
          if (!turnstileToken) return flash('请完成人机验证', false);
        }

        const res = await fetch('/api/register', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({
            username: form.username.trim(),
            password: form.password,
            realName: form.realName.trim(),
            cardType: form.cardType,
            cardNumber: form.cardNumber.trim(),
            gender: form.cardType === 'student' ? form.gender : null,
            turnstileToken: turnstileToken
          })
        });
        const data = await res.json().catch(() => ({ success: false, message: '注册失败，请稍后重试' }));
        flash(data.message || '注册失败', !!data.success);
        if (data.success) {
          setTimeout(() => { location.href = '/login.html'; }, 1500);
        } else if (captchaReady.value && window.turnstile) {
          window.turnstile.reset(widgetId);
        }
      }

      const labelled = (label, input) => [h('label', null, label), input];

      return () => h('div', { class: 'reg-card' }, [
        h('div', { class: 'logo' }, 'NM Account'),
        h('div', { class: 'sub' }, '创建您的账号'),

        h('form', {
          onSubmit: (e) => { e.preventDefault(); submit(); }
        }, [
          ...labelled('用户名', h('input', {
            value: form.username,
            placeholder: '3-32 位字母、数字或下划线',
            onInput: (e) => { form.username = e.target.value; }
          })),
          ...labelled('密码', h('input', {
            type: 'password',
            value: form.password,
            placeholder: '至少 6 位',
            onInput: (e) => { form.password = e.target.value; }
          })),
          ...labelled('真实姓名', h('input', {
            value: form.realName,
            placeholder: '请输入真实姓名',
            onInput: (e) => { form.realName = e.target.value; }
          })),

          h('label', null, '证件类型（二选一）'),
          h('div', { class: 'card-type' }, CARD_TYPES.map((t) => h('label', {
            key: t.value,
            class: form.cardType === t.value ? 'active' : '',
            onClick: () => { form.cardType = t.value; form.cardNumber = ''; hide(); }
          }, t.label))),

          form.cardType === 'student'
            ? h('div', { key: 'gender' }, [
                h('label', null, '性别'),
                h('select', {
                  value: form.gender,
                  onChange: (e) => { form.gender = e.target.value; }
                }, [
                  h('option', { value: '' }, '请选择性别'),
                  h('option', { value: 'male' }, '男'),
                  h('option', { value: 'female' }, '女')
                ])
              ])
            : null,

          ...labelled(form.cardType === 'student' ? '学籍号' : '借书证号',
            h('input', {
              value: form.cardNumber,
              placeholder: form.cardType === 'student' ? '请输入学籍号后六位' : '请输入借书证号',
              onInput: (e) => { form.cardNumber = e.target.value; }
            })),

          h('div', {
            ref: captchaBox,
            style: captchaReady.value ? 'margin-top:14px;' : 'display:none;'
          }),

          h('button', { class: 'btn', type: 'submit' }, '注 册')
        ]),

        h('div', {
          class: 'msg ' + (msg.ok ? 'ok' : 'err'),
          style: msg.show ? 'display:block' : 'display:none'
        }, msg.text),

        h('div', { class: 'alt' }, [
          '已有账号？',
          h('a', { href: '/login.html' }, '去登录'),
          '\u00a0·\u00a0',
          h('a', { href: '/' }, '返回主页')
        ])
      ]);
    }
  }).mount('#app');
})();
