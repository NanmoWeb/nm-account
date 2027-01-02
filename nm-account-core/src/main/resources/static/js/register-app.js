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
      const mode = ref('school');
      const pilotInfo = ref(null);
      const pilot = reactive({ code: '' });
      const msg = reactive({ show: false, ok: false, text: '' });
      const done = reactive({ show: false, applyCode: '', copied: false });
      const submitting = ref(false);
      const captchaReady = ref(false);
      const captchaBox = ref(null);
      // 人机验证：provider = turnstile | cap | none
      let captcha = { provider: 'none', sitekey: '', capEndpoint: '' };
      let widgetId = null;   // Turnstile 组件句柄
      let capWidget = null;  // Cap 组件元素
      let capNotice = null;   // 环境不支持时的提示节点
      let capToken = '';

      const flash = (text, ok) => { msg.text = text; msg.ok = ok; msg.show = true; };
      const hide = () => { msg.show = false; };

      async function copyCode() {
        if (!done.applyCode) return;
        try {
          await navigator.clipboard.writeText(done.applyCode);
        } catch (e) {
          // 非安全上下文（如 http）退回 textarea 复制
          const ta = document.createElement('textarea');
          ta.value = done.applyCode;
          ta.style.cssText = 'position:fixed;left:-9999px;';
          document.body.appendChild(ta);
          ta.select();
          try { document.execCommand('copy'); } catch (e2) {}
          document.body.removeChild(ta);
        }
        done.copied = true;
        setTimeout(() => { done.copied = false; }, 1800);
      }

      /* ---- 人机验证：按后台选择的提供商渲染组件 ---- */

      function loadScript(src, onload) {
        const script = document.createElement('script');
        script.src = src;
        script.async = true;
        script.defer = true;
        script.onload = onload;
        document.head.appendChild(script);
      }

      function renderTurnstile() {
        if (!window.turnstile || !captcha.sitekey || !captchaBox.value || widgetId !== null) return;
        widgetId = window.turnstile.render(captchaBox.value, { sitekey: captcha.sitekey });
      }

      function renderCap() {
        if (!captcha.capEndpoint || !captchaBox.value || capWidget) return;
        const widget = document.createElement('cap-widget');
        widget.setAttribute('data-cap-api-endpoint', captcha.capEndpoint);
        widget.addEventListener('solve', (e) => {
          capToken = (e.detail && e.detail.token) || '';
          hideCapNotice();
        });
        widget.addEventListener('reset', () => { capToken = ''; });
        // 刻意不做任何"降级求解"：无头浏览器、被剥离 worker/wasm 的自动化环境
        // 不是我们的用户，给出明确提示即可，绝不提供绕过验证的通路。
        widget.addEventListener('error', () => showCapUnsupported());
        captchaBox.value.appendChild(widget);
        capWidget = widget;
      }

      /** 环境不支持时的提示：只提示，不绕过 */
      function showCapUnsupported() {
        if (!captchaBox.value || capNotice) return;
        const notice = document.createElement('div');
        notice.className = 'cap-notice';
        notice.textContent = '当前浏览器环境无法完成人机验证（可能禁用了 WebAssembly / Worker，'
          + '或为无头、自动化浏览器）。请使用 Chrome、Edge、Firefox、Safari 等常规浏览器重试。';
        captchaBox.value.appendChild(notice);
        capNotice = notice;
      }

      function hideCapNotice() {
        if (capNotice && capNotice.parentNode) capNotice.parentNode.removeChild(capNotice);
        capNotice = null;
      }

      function resetCaptcha() {
        if (captcha.provider === 'turnstile' && window.turnstile && widgetId !== null) {
          window.turnstile.reset(widgetId);
        } else if (captcha.provider === 'cap') {
          capToken = '';
          hideCapNotice();
          if (capWidget && typeof capWidget.reset === 'function') {
            try { capWidget.reset(); } catch (e) { /* 忽略组件内部状态异常 */ }
          }
        }
      }

      function currentToken() {
        if (captcha.provider === 'turnstile') {
          return window.turnstile ? window.turnstile.getResponse(widgetId) : '';
        }
        if (captcha.provider === 'cap') {
          return capToken;
        }
        return '';
      }

      onMounted(async () => {
        try {
          const res = await fetch('/api/pilot/info');
          if (res.ok) pilotInfo.value = await res.json();
        } catch (e) { /* 试点未开放：保持不显示 */ }
        try {
          const res = await fetch('/api/captcha/config');
          const cfg = await res.json();
          if (!cfg.enabled || !cfg.provider || cfg.provider === 'none') return;
          captcha = {
            provider: cfg.provider,
            sitekey: cfg.sitekey || '',
            capEndpoint: cfg.capEndpoint || ''
          };
          captchaReady.value = true;
          await nextTick();
          if (captcha.provider === 'turnstile') {
            if (window.turnstile) {
              renderTurnstile();
            } else {
              loadScript('https://challenges.cloudflare.com/turnstile/v0/api.js?render=explicit',
                renderTurnstile);
            }
          } else if (captcha.provider === 'cap') {
            // 只加载 Cap 的核心库（自托管 widget + wasm），不依赖 Cap 服务端：
            // 挑战签发 / 兑换 / 令牌校验都由 captcha 插件内置提供（同源 /api/captcha/cap/）。
            window.CAP_CUSTOM_WASM_URL = '/vendor/cap/cap_wasm_bg.wasm';
            window.CAP_CUSTOM_HASHWX_URL = '/vendor/cap/hashwx.wasm';
            if (window.customElements && window.customElements.get('cap-widget')) {
              renderCap();
            } else {
              loadScript('/vendor/cap/cap-widget.js', renderCap);
            }
          }
        } catch (e) { /* 未配置或网络异常：保持不启用 */ }
      });

      async function submit() {
        if (submitting.value) return;
        if (!/^[A-Za-z0-9_]{3,32}$/.test(form.username)) {
          return flash('用户名须为 3-32 位字母、数字或下划线', false);
        }
        if (form.password.length < 6 || form.password.length > 64) {
          return flash('密码长度须为 6-64 位', false);
        }
        if (!form.realName.trim()) {
          return flash('请填写真实姓名', false);
        }
        if (mode.value === 'school') {
          if (form.cardType === 'student' && !form.gender) {
            return flash('请选择性别', false);
          }
          if (!form.cardNumber.trim()) {
            return flash(form.cardType === 'student' ? '请输入学籍号后六位' : '请输入借书证号', false);
          }
        } else if (!pilot.code.trim()) {
          return flash('请输入邀请码', false);
        }

        let turnstileToken = '';
        if (mode.value === 'school' && captchaReady.value) {
          turnstileToken = currentToken();
          if (!turnstileToken) return flash('请完成人机验证', false);
        }

        const isPilot = mode.value === 'pilot';
        const payload = isPilot
          ? {
              code: pilot.code.trim(),
              username: form.username.trim(),
              password: form.password,
              realName: form.realName.trim()
            }
          : {
              username: form.username.trim(),
              password: form.password,
              realName: form.realName.trim(),
              cardType: form.cardType,
              cardNumber: form.cardNumber.trim(),
              gender: form.cardType === 'student' ? form.gender : null,
              turnstileToken: turnstileToken
            };
        submitting.value = true;
        try {
          const res = await fetch(isPilot ? '/api/pilot/register' : '/api/register', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify(payload)
          });
          const data = await res.json().catch(() => ({ success: false, message: '注册失败，请稍后重试' }));
          if (data.success) {
            msg.show = false;
            done.applyCode = data.applyCode || '';
            done.show = true;
          } else {
            const text = data.message || '注册失败';
            if (text.includes('已被占用')) {
              flash('该用户名已被占用。如果这是你刚刚提交过的申请，请点击下方「查询审批状态」查看进度；否则请更换用户名。', false);
            } else {
              flash(text, false);
            }
            if (!isPilot && captchaReady.value) resetCaptcha();
          }
        } catch (e) {
          flash('网络异常，请稍后重试，不要重复提交', false);
        } finally {
          submitting.value = false;
        }
      }

      const labelled = (label, input) => [h('label', null, label), input];

      if (done.show) {
        return h('div', { class: 'auth-card reg-card' }, [
          h('h1', { class: 'auth-title' }, '注册申请已提交'),
          h('p', { class: 'auth-sub' }, '请保存下方查询码，凭码可查询审核状态'),
          h('div', { class: 'apply-note' }, '查询码'),
          h('button', {
            class: 'apply-code',
            type: 'button',
            title: '点击复制',
            onClick: copyCode
          }, done.applyCode),
          h('div', { class: 'apply-copy' }, done.copied ? '已复制到剪贴板' : '点击查询码即可复制'),
          h('a', { class: 'btn', href: '/status', style: 'display:block;text-align:center;' }, '查询审批状态'),
          h('button', {
            class: 'btn ghost',
            style: 'width:100%;margin-top:10px;',
            type: 'button',
            onClick: () => { location.href = '/login.html'; }
          }, '前往登录')
        ]);
      }

      const commonFields = () => [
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
        }))
      ];

      const tabs = () => pilotInfo.value && pilotInfo.value.open
        ? h('div', { class: 'reg-tabs' }, [
            h('button', {
              type: 'button',
              class: mode.value === 'school' ? 'on' : '',
              onClick: () => { mode.value = 'school'; hide(); }
            }, '本校学生'),
            h('button', {
              type: 'button',
              class: mode.value === 'pilot' ? 'on' : '',
              onClick: () => { mode.value = 'pilot'; hide(); }
            }, '外校试点')
          ])
        : null;

      const pilotForm = () => {
        const schools = (pilotInfo.value && pilotInfo.value.schools) || [];
        return h('form', { onSubmit: (e) => { e.preventDefault(); submit(); } }, [
          h('div', { class: 'pilot-note' }, '仅限受邀学校，凭一次性邀请码注册；邀请码使用后失效。'),
          ...schools.map((s) => h('div', { key: s.code, class: 'pilot-quota' },
            s.name + ' · 剩余 ' + s.remaining + ' 个名额')),
          ...labelled('邀请码', h('input', {
            value: pilot.code,
            placeholder: 'FF-XXXXXXXX',
            onInput: (e) => { pilot.code = e.target.value; }
          })),
          ...commonFields(),
          h('button', { class: 'btn', type: 'submit', disabled: submitting.value }, submitting.value ? '提交中…' : '注 册')
        ]);
      };

      const schoolForm = () => h('form', {
        onSubmit: (e) => { e.preventDefault(); submit(); }
      }, [
        ...commonFields(),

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

        h('button', { class: 'btn', type: 'submit', disabled: submitting.value }, submitting.value ? '提交中…' : '注 册')
      ]);

      return () => h('div', { class: 'auth-card reg-card' }, [
        h('h1', { class: 'auth-title' }, '创建您的账号'),
        h('p', { class: 'auth-sub' }, '填写以下信息注册 NM Account'),
        tabs(),
        mode.value === 'pilot' ? pilotForm() : schoolForm(),

        h('div', {
          class: 'msg ' + (msg.ok ? 'ok' : 'err'),
          style: msg.show ? 'display:block' : 'display:none'
        }, msg.text),

        h('div', { class: 'alt' }, '已有账号？'),
        h('div', { class: 'alt-actions' }, [
          h('a', { class: 'btn ghost', href: '/login.html' }, '去登录'),
          h('a', { class: 'btn ghost', href: '/status' }, '查询审批状态')
        ])
      ]);
    }
  }).mount('#app');
})();
