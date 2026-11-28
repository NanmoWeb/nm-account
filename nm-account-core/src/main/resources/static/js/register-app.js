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
      // 人机验证：provider = turnstile | cap | none
      let captcha = { provider: 'none', sitekey: '', capEndpoint: '' };
      let widgetId = null;   // Turnstile 组件句柄
      let capWidget = null;  // Cap 组件元素
      let capFallbackBox = null;
      let capWatchdog = null;
      let capToken = '';

      const flash = (text, ok) => { msg.text = text; msg.ok = ok; msg.show = true; };
      const hide = () => { msg.show = false; };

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
        });
        widget.addEventListener('reset', () => { capToken = ''; });
        // 官方 widget 依赖 blob Worker + wasm/crypto.subtle：部分浏览器（精简版 Chromium、
        // 企业策略限制、无头环境）会直接报错，此时自动降级为主线程求解，避免用户卡死。
        widget.addEventListener('error', () => renderCapFallback());
        captchaBox.value.appendChild(widget);
        capWidget = widget;
        clearTimeout(capWatchdog);
        capWatchdog = setTimeout(() => { if (!capToken) renderCapFallback(); }, 15000);
      }

      /** 兜底：用本站自带内核在主线程做工作量证明（协议与后端完全一致） */
      function renderCapFallback() {
        if (capFallbackBox || capToken) return;
        clearTimeout(capWatchdog);
        if (capWidget && capWidget.parentNode) capWidget.parentNode.removeChild(capWidget);
        capWidget = null;
        if (!captchaBox.value) return;

        const box = document.createElement('div');
        box.style.cssText = 'display:flex; align-items:center; gap:10px; padding:10px 12px;'
          + 'border:1px solid var(--border,#dfe3e8); border-radius:10px; font-size:13px;'
          + 'color:var(--muted,#667085); min-width:240px;';
        const dot = document.createElement('span');
        dot.style.cssText = 'width:18px;height:18px;border-radius:50%;border:2px solid #c7ccd4;'
          + 'border-top-color:#4b7bec; animation:capspin .8s linear infinite; flex:0 0 auto;';
        const wrap = document.createElement('div');
        wrap.style.cssText = 'flex:1;';
        const label = document.createElement('div');
        label.textContent = '正在验证，请稍候…';
        const track = document.createElement('div');
        track.style.cssText = 'height:4px;background:#edeff2;border-radius:2px;margin-top:6px;overflow:hidden;';
        const bar = document.createElement('div');
        bar.style.cssText = 'height:100%;width:0;background:#4b7bec;transition:width .2s;';
        track.appendChild(bar);
        wrap.appendChild(label);
        wrap.appendChild(track);
        box.appendChild(dot);
        box.appendChild(wrap);

        if (!document.getElementById('capspin-style')) {
          const style = document.createElement('style');
          style.id = 'capspin-style';
          style.textContent = '@keyframes capspin{to{transform:rotate(360deg)}}';
          document.head.appendChild(style);
        }
        captchaBox.value.appendChild(box);
        capFallbackBox = box;

        solveInFallback(label, bar, dot, box);
      }

      async function solveInFallback(label, bar, dot, box) {
        try {
          if (!window.NmCap) {
            await new Promise((resolve, reject) => {
              const script = document.createElement('script');
              script.src = '/vendor/cap/nm-cap.js';
              script.onload = resolve;
              script.onerror = () => reject(new Error('内核加载失败'));
              document.head.appendChild(script);
            });
          }
          const result = await window.NmCap.solve(captcha.capEndpoint, (p) => {
            bar.style.width = p + '%';
            label.textContent = p < 100 ? '正在验证… ' + p + '%' : '验证通过';
          });
          capToken = result.token;
          bar.style.width = '100%';
          label.textContent = '✓ 已验证你是真人';
          label.style.color = '#12b76a';
          if (dot) { dot.style.animation = 'none'; dot.style.borderColor = '#12b76a'; }
        } catch (err) {
          label.textContent = '验证失败：' + (err && err.message ? err.message : '未知错误') + '，点击重试';
          label.style.color = '#f04438';
          if (dot) dot.style.display = 'none';
          if (box) box.style.cursor = 'pointer';
          if (box) box.onclick = () => { box.remove(); capFallbackBox = null; renderCapFallback(); };
        }
      }

      function resetCaptcha() {
        if (captcha.provider === 'turnstile' && window.turnstile && widgetId !== null) {
          window.turnstile.reset(widgetId);
        } else if (captcha.provider === 'cap') {
          capToken = '';
          clearTimeout(capWatchdog);
          if (capWidget && typeof capWidget.reset === 'function') {
            try { capWidget.reset(); } catch (e) { /* 忽略组件内部状态异常 */ }
          }
          if (capFallbackBox) {
            // 令牌一次性使用：失败后重新走一遍求解
            capFallbackBox.remove();
            capFallbackBox = null;
            renderCapFallback();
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
          turnstileToken = currentToken();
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
        } else if (captchaReady.value) {
          resetCaptcha();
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
