/*!
 * NM Account 主题接口（window.NMTheme）
 * ------------------------------------------------------------
 * 统一定义 / 获取 / 切换界面主题配置（颜色、字体、圆角、间距、阴影、动效、布局）。
 *
 * 快速用法：
 *   NMTheme.list()                       // 列出已注册主题（id / name / description）
 *   NMTheme.get('default')               // 获取完整解析后的主题配置
 *   NMTheme.tokens('brand')              // 只取 token 树（colors / fonts / radii / spacing ...）
 *   NMTheme.value('colors.primary')      // 当前主题某个 token 的值
 *   NMTheme.varName('colors.primary')    // → '--nm-color-primary'
 *   NMTheme.set('brand')                 // 切换主题（写入 localStorage 并立即生效）
 *   NMTheme.register({ id, name, description, mode, tokens: { colors: {...}, radii: {...} } })
 *   NMTheme.onChange(fn)                 // 订阅主题变化，返回取消订阅函数
 *   NMTheme.mount(el)                    // 在容器内挂载主题切换控件
 *   预览：URL 加 ?theme=brand 可临时预览主题（不写入 localStorage）
 *
 * 约定的 token 路径与 CSS 变量：
 *   colors.primary        → --nm-color-primary
 *   fonts.familyBase      → --nm-font-family-base
 *   radii.lg              → --nm-radius-lg
 *   spacing.4             → --nm-spacing-4
 *   shadows.sm            → --nm-shadow-sm
 *   motion.fast           → --nm-motion-fast
 *   layout.navbarHeight   → --nm-layout-navbar-height
 *
 * 默认主题的最终取值同时以内联 CSS 变量写在 style.css 的 :root（无 JS 兜底），
 * 修改默认 token 时两处需保持一致；其他主题只需给出覆盖项，未覆盖的继承 default。
 * 页面上的 `[data-theme-switcher]` 容器会被自动挂载切换控件。
 */
(function (global) {
  'use strict';

  var STORAGE_KEY = 'nm.theme';
  var DEFAULT_ID = 'default';
  var STYLE_ID = 'nm-theme-runtime-style';
  var PREFIX = {
    colors: 'color',
    fonts: 'font',
    radii: 'radius',
    spacing: 'spacing',
    shadows: 'shadow',
    motion: 'motion',
    layout: 'layout'
  };
  var CATEGORY_ALIAS = {
    color: 'colors', colors: 'colors',
    font: 'fonts', fonts: 'fonts',
    radius: 'radii', radii: 'radii',
    spacing: 'spacing',
    shadow: 'shadows', shadows: 'shadows',
    motion: 'motion',
    layout: 'layout'
  };

  /* ---------- 默认主题（与 style.css :root 保持一致） ---------- */
  var BASE_TOKENS = {
    colors: {
      primary: '#1a73e8',
      primaryHover: '#1765cc',
      primaryActive: '#1558b0',
      primarySoft: '#e8f0fe',
      onPrimary: '#ffffff',
      bg: '#f6f8fc',
      surface: '#ffffff',
      surfaceSubtle: '#f8f9fa',
      surfaceHover: '#f1f3f4',
      text: '#202124',
      textMuted: '#5f6368',
      textFaint: '#80868b',
      border: '#dadce0',
      borderSubtle: '#e8eaed',
      danger: '#d93025',
      dangerHover: '#b3261e',
      dangerSoft: '#fce8e6',
      dangerText: '#c5221f',
      success: '#188038',
      successSoft: '#e6f4ea',
      warning: '#b06000',
      warningSoft: '#fef7e0',
      infoText: '#0b2f6b',
      overlay: 'rgba(0, 0, 0, .45)',
      focusRing: 'rgba(26, 115, 232, .15)',
      authPageBg: '#f0f4f9',
      authPanelBg: '#eef3fd',
      authPanelText: '#202124',
      authPanelMuted: '#5f6368',
      authPanelAccent: 'rgba(26, 115, 232, .12)',
      logoPlateBg: '#ffffff',
      toastBg: '#202124',
      toastText: '#ffffff',
      badgeAdminBg: '#fef7e0',
      badgeAdminText: '#b06000',
      badgeTeacherBg: '#e6f4ea',
      badgeTeacherText: '#1e7e34',
      badgeUserBg: '#e8f0fe',
      badgeUserText: '#1a73e8'
    },
    fonts: {
      familyBase: 'Roboto, "PingFang SC", "Microsoft YaHei", sans-serif',
      familyMono: 'ui-monospace, SFMono-Regular, Menlo, monospace',
      sizeXs: '12px',
      sizeSm: '13px',
      sizeBase: '14px',
      sizeMd: '15px',
      sizeLg: '16px',
      sizeXl: '18px',
      sizeXxl: '20px',
      sizeDisplaySm: '24px',
      sizeDisplayMd: '30px',
      sizeDisplayLg: '36px',
      weightRegular: '400',
      weightMedium: '500',
      weightSemibold: '600',
      weightBold: '700',
      lineHeightTight: '1.25',
      lineHeightBase: '1.5',
      lineHeightRelaxed: '1.7'
    },
    radii: {
      xs: '4px',
      sm: '6px',
      md: '8px',
      lg: '10px',
      xl: '12px',
      xxl: '16px',
      '3xl': '28px',
      pill: '999px'
    },
    spacing: {
      '1': '4px', '2': '8px', '3': '12px', '4': '16px', '5': '20px', '6': '24px',
      '7': '28px', '8': '32px', '10': '40px', '12': '48px', '14': '56px', '16': '64px'
    },
    shadows: {
      none: 'none',
      sm: '0 1px 4px rgba(0, 0, 0, .08)',
      md: '0 1px 2px rgba(60, 64, 67, .15)',
      lg: '0 6px 20px rgba(0, 0, 0, .22)',
      xl: '0 12px 40px rgba(0, 0, 0, .22)'
    },
    motion: {
      fast: '150ms ease',
      normal: '250ms ease',
      slow: '300ms ease'
    },
    layout: {
      navbarHeight: '60px',
      containerMax: '1080px',
      authMax: '1080px'
    }
  };

  /* ---------- 内置主题 ---------- */
  var BUILTIN_THEMES = [
    {
      id: 'default',
      name: '简约蓝',
      description: '默认 · 清爽 Material 风格',
      mode: 'light',
      swatch: ['#1a73e8', '#ffffff', '#202124'],
      tokens: {}
    },
    {
      id: 'brand',
      name: '南模绛红',
      description: '品牌主题 · 绛红与暖白',
      mode: 'light',
      swatch: ['#8c1d32', '#f7f4ef', '#1f2328'],
      tokens: {
        colors: {
          primary: '#8c1d32',
          primaryHover: '#741528',
          primaryActive: '#5f1020',
          primarySoft: '#fbeef0',
          onPrimary: '#ffffff',
          bg: '#f7f4ef',
          surface: '#ffffff',
          surfaceSubtle: '#faf7f2',
          surfaceHover: '#f4efe7',
          text: '#1f2328',
          textMuted: '#5b6168',
          textFaint: '#7c8288',
          border: '#e3dcd2',
          borderSubtle: '#ece5db',
          danger: '#b3261e',
          dangerHover: '#8c1d18',
          dangerSoft: '#fce8e6',
          dangerText: '#b3261e',
          success: '#1e7e34',
          successSoft: '#e6f4ea',
          warning: '#8a5a00',
          warningSoft: '#fdf3dc',
          infoText: '#741528',
          overlay: 'rgba(24, 12, 14, .5)',
          focusRing: 'rgba(140, 29, 50, .18)',
          authPageBg: '#f3efe8',
          authPanelBg: '#6f1726',
          authPanelText: '#fff8f2',
          authPanelMuted: '#ecd3cd',
          authPanelAccent: 'rgba(255, 255, 255, .12)',
          logoPlateBg: '#fffdf9',
          badgeAdminBg: '#fdf3dc',
          badgeAdminText: '#8a5a00',
          badgeTeacherBg: '#e6f4ea',
          badgeTeacherText: '#1e7e34',
          badgeUserBg: '#fbeef0',
          badgeUserText: '#8c1d32'
        },
        radii: { lg: '12px' }
      }
    },
    {
      id: 'dark',
      name: '深色',
      description: '暗色主题 · 低亮度护眼',
      mode: 'dark',
      swatch: ['#8ab4f8', '#1b1e23', '#e8eaed'],
      tokens: {
        colors: {
          primary: '#8ab4f8',
          primaryHover: '#aecbfa',
          primaryActive: '#d2e3fc',
          primarySoft: '#1e2b3d',
          onPrimary: '#0b1d3a',
          bg: '#121417',
          surface: '#1b1e23',
          surfaceSubtle: '#20242a',
          surfaceHover: '#262b33',
          text: '#e8eaed',
          textMuted: '#9aa0a6',
          textFaint: '#80868b',
          border: '#2f343b',
          borderSubtle: '#2a2f36',
          danger: '#f28b82',
          dangerHover: '#f6ada7',
          dangerSoft: '#3b1f1e',
          dangerText: '#f28b82',
          success: '#81c995',
          successSoft: '#1f3327',
          warning: '#fdd663',
          warningSoft: '#3a2f1a',
          infoText: '#c9d8f2',
          overlay: 'rgba(0, 0, 0, .6)',
          focusRing: 'rgba(138, 180, 248, .25)',
          authPageBg: '#121417',
          authPanelBg: '#1a2434',
          authPanelText: '#e8eaed',
          authPanelMuted: '#9aa0a6',
          authPanelAccent: 'rgba(138, 180, 248, .10)',
          logoPlateBg: '#ffffff',
          toastBg: '#2a2f36',
          toastText: '#e8eaed',
          badgeAdminBg: '#3a2f1a',
          badgeAdminText: '#fdd663',
          badgeTeacherBg: '#1f3327',
          badgeTeacherText: '#81c995',
          badgeUserBg: '#1e2b3d',
          badgeUserText: '#8ab4f8'
        },
        shadows: {
          sm: '0 1px 4px rgba(0, 0, 0, .45)',
          md: '0 1px 2px rgba(0, 0, 0, .5)',
          lg: '0 8px 24px rgba(0, 0, 0, .55)',
          xl: '0 16px 48px rgba(0, 0, 0, .6)'
        }
      }
    }
  ];

  /* ---------- 工具函数 ---------- */
  function isPlainObject(v) {
    return v && typeof v === 'object' && !Array.isArray(v);
  }

  function deepClone(v) {
    if (!isPlainObject(v)) return v;
    var out = {};
    Object.keys(v).forEach(function (k) { out[k] = deepClone(v[k]); });
    return out;
  }

  function deepMerge(base, override) {
    var out = deepClone(base);
    if (!isPlainObject(override)) return out;
    Object.keys(override).forEach(function (k) {
      if (isPlainObject(override[k]) && isPlainObject(out[k])) {
        out[k] = deepMerge(out[k], override[k]);
      } else {
        out[k] = deepClone(override[k]);
      }
    });
    return out;
  }

  function kebab(key) {
    return String(key)
      .replace(/([a-z0-9])([A-Z])/g, '$1-$2')
      .replace(/([A-Z]+)([A-Z][a-z])/g, '$1-$2')
      .replace(/[_\s]+/g, '-')
      .toLowerCase();
  }

  function cssVarName(category, key) {
    var prefix = PREFIX[category] || category;
    return '--nm-' + prefix + '-' + kebab(key);
  }

  function flattenTokens(tokens) {
    var vars = {};
    Object.keys(tokens || {}).forEach(function (category) {
      var group = tokens[category];
      if (!isPlainObject(group)) return;
      Object.keys(group).forEach(function (key) {
        vars[cssVarName(category, key)] = String(group[key]);
      });
    });
    return vars;
  }

  function normalizePath(path) {
    var parts = String(path).split('.');
    if (parts.length < 2) return null;
    var category = CATEGORY_ALIAS[parts[0]] || parts[0];
    return { category: category, key: parts.slice(1).join('.'), full: category + '.' + parts.slice(1).join('.') };
  }

  function lookupPath(obj, path) {
    var cur = obj;
    var parts = String(path).split('.');
    for (var i = 0; i < parts.length; i++) {
      if (cur == null) return undefined;
      cur = cur[parts[i]];
    }
    return cur;
  }

  /* ---------- 主题注册表 ---------- */
  var registry = [];

  function findIndex(id) {
    for (var i = 0; i < registry.length; i++) {
      if (registry[i].id === id) return i;
    }
    return -1;
  }

  function find(id) {
    var i = findIndex(id);
    return i >= 0 ? registry[i] : null;
  }

  function normalizeDefinition(def) {
    if (!isPlainObject(def)) throw new TypeError('NMTheme.register: 主题定义必须是对象');
    if (!def.id || !/^[a-z0-9][a-z0-9-]*$/.test(def.id)) {
      throw new TypeError('NMTheme.register: id 须为小写字母/数字/连字符');
    }
    if (!def.name) throw new TypeError('NMTheme.register: 缺少 name');
    if (def.tokens != null && !isPlainObject(def.tokens)) {
      throw new TypeError('NMTheme.register: tokens 必须是对象');
    }
    var tokens = def.tokens || {};
    // 兼容扁平 token 写法：直接传 { colors: {...}, radii: {...} } 或 { 'colors.primary': '#..' }
    var normalized = {};
    Object.keys(tokens).forEach(function (k) {
      if (k.indexOf('.') >= 0) {
        var seg = k.split('.');
        var cat = CATEGORY_ALIAS[seg[0]] || seg[0];
        if (!normalized[cat]) normalized[cat] = {};
        normalized[cat][seg.slice(1).join('.')] = tokens[k];
      } else if (isPlainObject(tokens[k])) {
        normalized[k] = deepMerge(normalized[k] || {}, tokens[k]);
      } else {
        throw new TypeError('NMTheme.register: 未知 token 分组 "' + k + '"');
      }
    });
    return {
      id: def.id,
      name: String(def.name),
      description: def.description ? String(def.description) : '',
      mode: def.mode === 'dark' ? 'dark' : 'light',
      swatch: Array.isArray(def.swatch) ? def.swatch.slice(0, 3) : null,
      tokens: normalized,
      custom: true
    };
  }

  function register(def) {
    var theme = normalizeDefinition(def);
    var existing = findIndex(theme.id);
    if (existing >= 0) registry[existing] = theme; else registry.push(theme);
    refreshMounted();
    return resolveConfig(theme.id);
  }

  function resolveConfig(id) {
    var theme = find(id) || find(DEFAULT_ID);
    var merged = deepMerge(BASE_TOKENS, theme.tokens);
    return {
      id: theme.id,
      name: theme.name,
      description: theme.description,
      mode: theme.mode,
      swatch: theme.swatch || deriveSwatch(merged),
      tokens: merged
    };
  }

  function deriveSwatch(tokens) {
    var c = tokens.colors || {};
    return [c.primary, c.surface || c.bg, c.text];
  }

  /* ---------- 应用主题 ---------- */
  var appliedKeys = [];
  var current = DEFAULT_ID;
  var listeners = [];

  function readSaved() {
    try {
      var saved = global.localStorage && global.localStorage.getItem(STORAGE_KEY);
      return saved && find(saved) ? saved : null;
    } catch (e) {
      return null;
    }
  }

  function writeSaved(id) {
    try {
      if (global.localStorage) global.localStorage.setItem(STORAGE_KEY, id);
    } catch (e) { /* 无痕模式等场景忽略持久化失败 */ }
  }

  function clearInlineVars(root) {
    for (var i = 0; i < appliedKeys.length; i++) {
      root.style.removeProperty(appliedKeys[i]);
    }
    appliedKeys = [];
  }

  function applyToDocument(id) {
    var theme = find(id) || find(DEFAULT_ID);
    var root = global.document.documentElement;
    var config = resolveConfig(theme.id);
    root.setAttribute('data-theme', config.id);
    if (root.style) root.style.colorScheme = config.mode;
    // 切回 default 时清掉内联变量，交给 style.css 的 :root 默认值（同时兼容未引入 style.css 的页面 fallback）
    if (config.id === DEFAULT_ID) {
      clearInlineVars(root);
      return config;
    }
    // 先清旧值再写入完整解析结果，避免残留上一个主题的覆盖
    clearInlineVars(root);
    var vars = flattenTokens(config.tokens);
    Object.keys(vars).forEach(function (name) {
      root.style.setProperty(name, vars[name]);
      appliedKeys.push(name);
    });
    return config;
  }

  function set(id, options) {
    if (!find(id)) {
      if (global.console && console.warn) console.warn('[NMTheme] 未找到主题: ' + id);
      return false;
    }
    var changed = current !== id;
    current = id;
    var config = applyToDocument(id);
    if (!options || options.persist !== false) writeSaved(id);
    refreshMounted();
    if (changed) {
      listeners.slice().forEach(function (fn) {
        try { fn(config); } catch (e) { /* 订阅方异常不影响主题切换 */ }
      });
      try {
        global.dispatchEvent(new CustomEvent('nm:themechange', { detail: config }));
      } catch (e) { /* 老环境忽略 */ }
    }
    return true;
  }

  function currentConfig() { return resolveConfig(current); }

  /* ---------- 运行时样式（切换控件 / 菜单，自带兜底，不依赖宿主 CSS） ---------- */
  function ensureRuntimeStyle() {
    if (!global.document || global.document.getElementById(STYLE_ID)) return;
    var style = global.document.createElement('style');
    style.id = STYLE_ID;
    style.textContent = [
      '.nm-theme{position:relative;display:inline-flex;align-items:center;font-family:var(--nm-font-family-base,Roboto,"PingFang SC","Microsoft YaHei",sans-serif);}',
      '.nm-theme-btn{display:inline-flex;align-items:center;justify-content:center;width:36px;height:36px;border-radius:50%;border:none;background:transparent;color:var(--nm-color-text-muted,#5f6368);cursor:pointer;transition:background var(--nm-motion-fast,150ms ease),color var(--nm-motion-fast,150ms ease);}',
      '.nm-theme-btn:hover{background:var(--nm-color-surface-hover,#f1f3f4);color:var(--nm-color-text,#202124);}',
      '.nm-theme-btn:focus-visible{outline:2px solid var(--nm-color-primary,#1a73e8);outline-offset:2px;}',
      '.nm-theme-btn svg{width:18px;height:18px;display:block;}',
      '.nm-theme-menu{position:absolute;top:calc(100% + 8px);right:0;min-width:216px;padding:6px;background:var(--nm-color-surface,#fff);border:1px solid var(--nm-color-border,#dadce0);border-radius:var(--nm-radius-xl,12px);box-shadow:var(--nm-shadow-lg,0 6px 20px rgba(0,0,0,.22));z-index:120;}',
      '.nm-theme-menu[hidden]{display:none;}',
      '.nm-theme-opt{display:flex;align-items:center;gap:10px;width:100%;padding:9px 10px;border:none;border-radius:var(--nm-radius-md,8px);background:transparent;color:var(--nm-color-text,#202124);font:inherit;font-size:var(--nm-font-size-base,14px);text-align:left;cursor:pointer;}',
      '.nm-theme-opt:hover,.nm-theme-opt:focus-visible{background:var(--nm-color-surface-hover,#f1f3f4);outline:none;}',
      '.nm-theme-swatch{display:inline-flex;flex:none;width:30px;height:30px;border-radius:50%;overflow:hidden;border:1px solid var(--nm-color-border,#dadce0);}',
      '.nm-theme-swatch i{display:block;width:10px;height:100%;}',
      '.nm-theme-opt-text{flex:1;min-width:0;display:flex;flex-direction:column;gap:1px;}',
      '.nm-theme-opt-name{font-size:var(--nm-font-size-base,14px);color:var(--nm-color-text,#202124);line-height:1.3;}',
      '.nm-theme-opt-desc{font-size:var(--nm-font-size-xs,12px);color:var(--nm-color-text-muted,#5f6368);line-height:1.3;}',
      '.nm-theme-check{flex:none;width:16px;height:16px;color:var(--nm-color-primary,#1a73e8);}',
      '.theme-corner{position:fixed;top:16px;right:20px;z-index:60;}',
      '@media (max-width:640px){.theme-corner{top:10px;right:12px;}}'
    ].join('\n');
    (global.document.head || global.document.documentElement).appendChild(style);
  }

  function iconSvg(kind) {
    var paths = {
      palette: '<path d="M12 22a10 10 0 1 1 0-20 10 10 0 0 1 10 10c0 1.66-1.34 3-3 3h-2.1a2 2 0 0 0-1.6 3.2c.3.4.4.9.2 1.4-.3.9-1.2 1.4-2.1 1.4Z"/><circle cx="7.5" cy="10.5" r="1"/><circle cx="12" cy="7.5" r="1"/><circle cx="16.5" cy="10.5" r="1"/>',
      check: '<path d="M20 6 9 17l-5-5"/>'
    };
    return '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">' + paths[kind] + '</svg>';
  }

  var svgNs = 'http://www.w3.org/2000/svg';
  function createSvg(kind) {
    var holder = global.document.createElement('span');
    holder.innerHTML = iconSvg(kind);
    return holder.firstChild;
  }

  /* ---------- 切换控件 ---------- */
  function mount(root) {
    if (!root || root.dataset.nmThemeMounted === '1') return;
    root.dataset.nmThemeMounted = '1';
    ensureRuntimeStyle();
    var wrap = global.document.createElement('div');
    wrap.className = 'nm-theme';
    var btn = global.document.createElement('button');
    btn.type = 'button';
    btn.className = 'nm-theme-btn';
    btn.setAttribute('aria-haspopup', 'menu');
    btn.setAttribute('aria-expanded', 'false');
    btn.appendChild(createSvg('palette'));
    var menu = global.document.createElement('div');
    menu.className = 'nm-theme-menu';
    menu.setAttribute('role', 'menu');
    menu.hidden = true;
    wrap.appendChild(btn);
    wrap.appendChild(menu);
    root.appendChild(wrap);

    function renderMenu() {
      menu.innerHTML = '';
      registry.forEach(function (t) {
        var cfg = resolveConfig(t.id);
        var opt = global.document.createElement('button');
        opt.type = 'button';
        opt.className = 'nm-theme-opt';
        opt.setAttribute('role', 'menuitemradio');
        opt.setAttribute('aria-checked', String(t.id === current));
        opt.dataset.themeId = t.id;
        var swatch = global.document.createElement('span');
        swatch.className = 'nm-theme-swatch';
        (cfg.swatch || []).forEach(function (color) {
          var seg = global.document.createElement('i');
          seg.style.background = color;
          swatch.appendChild(seg);
        });
        var text = global.document.createElement('span');
        text.className = 'nm-theme-opt-text';
        var name = global.document.createElement('span');
        name.className = 'nm-theme-opt-name';
        name.textContent = cfg.name;
        var desc = global.document.createElement('span');
        desc.className = 'nm-theme-opt-desc';
        desc.textContent = cfg.description || cfg.id;
        text.appendChild(name);
        text.appendChild(desc);
        opt.appendChild(swatch);
        opt.appendChild(text);
        if (t.id === current) {
          var check = createSvg('check');
          check.setAttribute('class', 'nm-theme-check');
          check.style.width = '16px';
          check.style.height = '16px';
          opt.appendChild(check);
        }
        opt.addEventListener('click', function () {
          set(t.id);
          close();
          btn.focus();
        });
        menu.appendChild(opt);
      });
    }

    function refreshButton() {
      var cfg = currentConfig();
      btn.title = '切换主题（当前：' + cfg.name + '）';
      btn.setAttribute('aria-label', '切换主题，当前：' + cfg.name);
    }

    function open() {
      renderMenu();
      menu.hidden = false;
      btn.setAttribute('aria-expanded', 'true');
      var first = menu.querySelector('.nm-theme-opt[aria-checked="true"]') || menu.querySelector('.nm-theme-opt');
      if (first) first.focus();
    }

    function close() {
      menu.hidden = true;
      btn.setAttribute('aria-expanded', 'false');
    }

    btn.addEventListener('click', function (e) {
      e.stopPropagation();
      if (menu.hidden) open(); else close();
    });

    wrap.addEventListener('keydown', function (e) {
      if (e.key === 'Escape' && !menu.hidden) {
        close();
        btn.focus();
      }
    });

    wrap._nmRefresh = function () {
      refreshButton();
      if (!menu.hidden) renderMenu();
    };
    refreshButton();
    mountedRoots.push(wrap);
  }

  var mountedRoots = [];

  function refreshMounted() {
    mountedRoots.forEach(function (wrap) {
      if (wrap._nmRefresh) wrap._nmRefresh();
    });
  }

  function mountAll(root) {
    var scope = root || global.document;
    if (!scope || !scope.querySelectorAll) return;
    var nodes = scope.querySelectorAll('[data-theme-switcher]');
    for (var i = 0; i < nodes.length; i++) mount(nodes[i]);
  }

  /* 点击外部 / Esc 全局关闭菜单 */
  if (global.document) {
    global.document.addEventListener('click', function (e) {
      var menus = global.document.querySelectorAll('.nm-theme-menu:not([hidden])');
      for (var i = 0; i < menus.length; i++) {
        var wrap = menus[i].parentNode;
        if (!wrap || !wrap.contains(e.target)) {
          menus[i].hidden = true;
          var btn = wrap && wrap.querySelector('.nm-theme-btn');
          if (btn) btn.setAttribute('aria-expanded', 'false');
        }
      }
    });
  }

  /* 跨标签页同步 */
  if (global.addEventListener) {
    global.addEventListener('storage', function (e) {
      if (e.key === STORAGE_KEY && e.newValue && find(e.newValue) && e.newValue !== current) {
        set(e.newValue, { persist: false });
      }
    });
  }

  /* ---------- 初始化 ---------- */
  BUILTIN_THEMES.forEach(function (t) { registry.push(normalizeDefinition(t)); });
  // 支持 ?theme=brand 预览指定主题（不写入 localStorage，方便文档/设计走查）
  var previewId = null;
  try {
    if (global.location && global.location.search) {
      previewId = new URLSearchParams(global.location.search).get('theme');
    }
  } catch (e) { previewId = null; }
  current = (previewId && find(previewId)) ? previewId : (readSaved() || DEFAULT_ID);
  applyToDocument(current);

  if (global.document) {
    if (global.document.readyState === 'loading') {
      global.document.addEventListener('DOMContentLoaded', function () { mountAll(); });
    } else {
      mountAll();
    }
  }

  /* ---------- 对外接口 ---------- */
  var api = {
    version: '1.0.0',
    storageKey: STORAGE_KEY,
    defaultTheme: DEFAULT_ID,

    /** 列出全部已注册主题（摘要） */
    list: function () {
      return registry.map(function (t) {
        return { id: t.id, name: t.name, description: t.description, mode: t.mode, custom: !!t.custom };
      });
    },

    /** 获取完整主题配置（含 id / name / description / mode / swatch / tokens） */
    get: function (id) {
      return resolveConfig(id || current);
    },

    /** 只取解析后的 token 树 */
    tokens: function (id) {
      return resolveConfig(id || current).tokens;
    },

    /** 当前主题 id */
    current: function () { return current; },

    /** 当前（或指定主题）某个 token 的值，如 value('colors.primary', 'brand') */
    value: function (path, id) {
      return lookupPath(resolveConfig(id || current).tokens, path);
    },

    /** token 路径 → CSS 变量名，如 varName('colors.primary') → '--nm-color-primary' */
    varName: function (path) {
      var norm = normalizePath(path);
      if (!norm) return null;
      return cssVarName(norm.category, norm.key);
    },

    /** 切换主题；options.persist=false 时不写入 localStorage */
    set: function (id, options) { return set(id, options); },
    apply: function (id, options) { return set(id, options); },

    /** 注册 / 覆盖主题，返回解析后的主题配置 */
    register: function (def) { return register(def); },

    /** 订阅主题切换，返回取消订阅函数 */
    onChange: function (fn) {
      if (typeof fn !== 'function') return function () {};
      listeners.push(fn);
      return function () {
        var i = listeners.indexOf(fn);
        if (i >= 0) listeners.splice(i, 1);
      };
    },

    /** 在指定容器或页面所有 [data-theme-switcher] 上挂载切换控件 */
    mount: function (root) {
      if (root && root.nodeType === 1) mount(root); else mountAll(root);
    }
  };

  global.NMTheme = api;
})(typeof window !== 'undefined' ? window : this);
