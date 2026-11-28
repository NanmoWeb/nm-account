/*
 * nm-cap.js —— 人机验证（Cap 协议）的自带内核与兜底求解器。
 *
 * 为什么需要它：
 *   官方 @cap.js/widget 把工作量证明放在 blob: Worker 里跑（wasm 或 crypto.subtle）。
 *   部分环境（精简/无头 Chromium、被企业策略限制的浏览器）里 blob Worker 拿不到
 *   crypto.subtle，WebAssembly 也不可用，组件就会直接显示「出错了。请重试。」，
 *   用户既过不了验证、也不知道为什么。
 *
 * 这个文件做两件事：
 *   1. 用纯 JS 实现蔡勒…呃，实现 SHA-256 与 Cap 的确定性 PRNG，协议与后端
 *      com.nm.plugin.captcha.CapChallenge 完全一致（同一套 salt/target 规则）；
 *   2. 在页面主线程求解（分片让出主线程，不冻结界面），作为 widget 失败时的兜底。
 *
 * 协议：
 *   POST {endpoint}challenge?wasm=0 → {challenge:{c,s,d}, token, expires}
 *   第 i 题（i 从 1 开始）：salt = prng(token + i, s)，target = prng(token + i + "d", d)
 *   求最小 n 使 sha256hex(salt + n) 以 target 开头
 *   POST {endpoint}redeem {token, solutions:[n...]} → {success, token}
 */
(function () {
  'use strict';

  /* ---------------- SHA-256（纯 JS，输入为 UTF-8 字节） ---------------- */

  const K = [
    0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
    0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
    0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
    0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
    0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
    0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
    0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
    0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2
  ];

  const H0 = [0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a, 0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19];

  /* 热路径优化：
     - 消息缓冲区、W/BLK 全部复用，单次哈希零分配；
     - 单块（salt+数字+填充 ≤ 64 字节）走专用快路径，双块才走通用路径。 */
  const MSG = new Uint8Array(128);
  const W = new Int32Array(64);
  const BLK = new Int32Array(16);

  /** 压缩一个 64 字节块，结果累加到 h[8] */
  function compress(msg, off, h) {
    for (let i = 0; i < 16; i++) {
      const p = off + i * 4;
      BLK[i] = (msg[p] << 24) | (msg[p + 1] << 16) | (msg[p + 2] << 8) | msg[p + 3];
    }
    for (let i = 0; i < 16; i++) W[i] = BLK[i];
    for (let i = 16; i < 64; i++) {
      const x = W[i - 15], y = W[i - 2];
      const s0 = ((x >>> 7) | (x << 25)) ^ ((x >>> 18) | (x << 14)) ^ (x >>> 3);
      const s1 = ((y >>> 17) | (y << 15)) ^ ((y >>> 19) | (y << 13)) ^ (y >>> 10);
      W[i] = (W[i - 16] + s0 + W[i - 7] + s1) | 0;
    }
    let a = h[0], b = h[1], c = h[2], d = h[3], e = h[4], f = h[5], g = h[6], k = h[7];
    for (let i = 0; i < 64; i++) {
      const S1 = ((e >>> 6) | (e << 26)) ^ ((e >>> 11) | (e << 21)) ^ ((e >>> 25) | (e << 7));
      const ch = (e & f) ^ (~e & g);
      const t1 = (k + S1 + ch + K[i] + W[i]) | 0;
      const S0 = ((a >>> 2) | (a << 30)) ^ ((a >>> 13) | (a << 19)) ^ ((a >>> 22) | (a << 10));
      const maj = (a & b) ^ (a & c) ^ (b & c);
      const t2 = (S0 + maj) | 0;
      k = g; g = f; f = e; e = (d + t1) | 0;
      d = c; c = b; b = a; a = (t1 + t2) | 0;
    }
    h[0] = (h[0] + a) | 0; h[1] = (h[1] + b) | 0; h[2] = (h[2] + c) | 0; h[3] = (h[3] + d) | 0;
    h[4] = (h[4] + e) | 0; h[5] = (h[5] + f) | 0; h[6] = (h[6] + g) | 0; h[7] = (h[7] + k) | 0;
  }

  /**
   * 计算 sha256(salt + 十进制 n)，把 32 字节摘要写进 out。
   * salt 字节已预先写入 MSG 开头，长度 saltLen。
   */
  function hashWithNonce(saltLen, n, out) {
    const digits = n === 0 ? 1 : Math.floor(Math.log10(n)) + 1;
    const total = saltLen + digits;
    // 写数字（反向着写，零字符串分配）
    let tmp = n;
    for (let k = digits - 1; k >= 0; k--) {
      MSG[saltLen + k] = 48 + (tmp % 10);
      tmp = (tmp - (tmp % 10)) / 10;
    }
    const bitLen = total * 8;

    if (total + 9 <= 64) {
      MSG[total] = 0x80;
      for (let k = total + 1; k < 56; k++) MSG[k] = 0;
      // 64 位大端长度：[56..63]，高位恒 0（消息远短于 2^29 字节）
      MSG[56] = 0; MSG[57] = 0; MSG[58] = 0; MSG[59] = 0;
      MSG[60] = (bitLen >>> 24) & 0xff;
      MSG[61] = (bitLen >>> 16) & 0xff;
      MSG[62] = (bitLen >>> 8) & 0xff;
      MSG[63] = bitLen & 0xff;
      const h = H_TMP;
      h[0] = H0[0]; h[1] = H0[1]; h[2] = H0[2]; h[3] = H0[3];
      h[4] = H0[4]; h[5] = H0[5]; h[6] = H0[6]; h[7] = H0[7];
      compress(MSG, 0, h);
      for (let i = 0; i < 8; i++) {
        const v = h[i];
        out[i * 4] = (v >>> 24) & 0xff;
        out[i * 4 + 1] = (v >>> 16) & 0xff;
        out[i * 4 + 2] = (v >>> 8) & 0xff;
        out[i * 4 + 3] = v & 0xff;
      }
      return out;
    }

    // 罕见：消息跨两个块（salt 很长），走通用路径
    const blockLen = total + 1 + 8 <= 128 ? 128 : 192;
    MSG[total] = 0x80;
    for (let k = total + 1; k < blockLen - 8; k++) MSG[k] = 0;
    MSG[blockLen - 8] = 0; MSG[blockLen - 7] = 0; MSG[blockLen - 6] = 0; MSG[blockLen - 5] = 0;
    MSG[blockLen - 4] = (bitLen >>> 24) & 0xff;
    MSG[blockLen - 3] = (bitLen >>> 16) & 0xff;
    MSG[blockLen - 2] = (bitLen >>> 8) & 0xff;
    MSG[blockLen - 1] = bitLen & 0xff;
    const h = H_TMP;
    h[0] = H0[0]; h[1] = H0[1]; h[2] = H0[2]; h[3] = H0[3];
    h[4] = H0[4]; h[5] = H0[5]; h[6] = H0[6]; h[7] = H0[7];
    for (let off = 0; off < blockLen; off += 64) compress(MSG, off, h);
    for (let i = 0; i < 8; i++) {
      const v = h[i];
      out[i * 4] = (v >>> 24) & 0xff;
      out[i * 4 + 1] = (v >>> 16) & 0xff;
      out[i * 4 + 2] = (v >>> 8) & 0xff;
      out[i * 4 + 3] = v & 0xff;
    }
    return out;
  }

  const H_TMP = new Int32Array(8);
  const DIGEST = new Uint8Array(32);

  /** 对外仍暴露一个「整段字符串」哈希，便于自测 */
  function sha256Hex(str) {
    const bytes = new TextEncoder().encode(str);
    const h = H_TMP;
    h[0] = H0[0]; h[1] = H0[1]; h[2] = H0[2]; h[3] = H0[3];
    h[4] = H0[4]; h[5] = H0[5]; h[6] = H0[6]; h[7] = H0[7];
    const total = bytes.length;
    const blockLen = total + 9 <= 64 ? 64 : (total + 9 <= 128 ? 128 : 192);
    MSG.fill(0, 0, blockLen);
    MSG.set(bytes, 0);
    MSG[total] = 0x80;
    const bitLen = total * 8;
    MSG[blockLen - 8] = Math.floor(bitLen / 4294967296) & 0xff;
    MSG[blockLen - 7] = 0;
    MSG[blockLen - 6] = 0;
    MSG[blockLen - 5] = 0;
    MSG[blockLen - 4] = (bitLen >>> 24) & 0xff;
    MSG[blockLen - 3] = (bitLen >>> 16) & 0xff;
    MSG[blockLen - 2] = (bitLen >>> 8) & 0xff;
    MSG[blockLen - 1] = bitLen & 0xff;
    for (let off = 0; off < blockLen; off += 64) compress(MSG, off, h);
    let out = '';
    for (let i = 0; i < 8; i++) {
      out += (h[i] >>> 0).toString(16).padStart(8, '0');
    }
    return out;
  }

  /* ---------------- Cap 的确定性 PRNG（与后端 CapChallenge.prng 一致） ---------------- */

  function fnv1a(str) {
    let hash = 0x811c9dc5; // 2166136261
    for (let i = 0; i < str.length; i++) {
      hash ^= str.charCodeAt(i);
      hash += (hash << 1) + (hash << 4) + (hash << 7) + (hash << 8) + (hash << 24);
    }
    return hash >>> 0;
  }

  function prng(seed, length) {
    let state = fnv1a(seed);
    let out = '';
    while (out.length < length) {
      state ^= state << 13;
      state ^= state >>> 17;
      state ^= state << 5;
      state = state >>> 0;
      out += state.toString(16).padStart(8, '0');
    }
    return out.substring(0, length);
  }

  /* ---------------- 求解 ---------------- */

  function hexToBytes(hex) {
    const n = hex.length % 2 === 0 ? hex.length : hex.length + 1;
    const padded = hex.length % 2 === 0 ? hex : hex + '0';
    const bytes = new Uint8Array(n / 2);
    for (let i = 0; i < bytes.length; i++) {
      bytes[i] = parseInt(padded.substring(i * 2, i * 2 + 2), 16);
    }
    return bytes;
  }

  /** 比较 hash 前缀是否等于 target（target 为十六进制字符串，允许奇数长度） */
  function startsWith(hashBytes, targetBytes, bitRemainder, lastMask) {
    for (let i = 0; i < targetBytes.length; i++) {
      if (hashBytes[i] !== targetBytes[i]) return false;
    }
    if (bitRemainder > 0) {
      const idx = targetBytes.length;
      if ((hashBytes[idx] & lastMask) !== (targetBytes[idx] & lastMask)) return false;
    }
    return true;
  }

  const encoder = new TextEncoder();
  const yieldToUI = () => new Promise((resolve) => setTimeout(resolve, 0));

  /**
   * 求解一道题。分片执行，每片后让出主线程，页面不会卡死。
   * @returns {Promise<number>}
   */
  async function solveOne(seed, index, size, difficulty) {
    const salt = prng(seed + index, size);
    const targetHex = prng(seed + index + 'd', difficulty);
    const targetBytes = hexToBytes(targetHex);
    const bitRemainder = (targetHex.length * 4) % 8;
    const lastMask = bitRemainder > 0 ? (0xff << (8 - bitRemainder)) & 0xff : 0;
    const fullBytes = targetBytes.length - (bitRemainder > 0 ? 1 : 0);

    // salt 预先写进复用缓冲区，之后每次只改数字与填充
    const saltBytes = new TextEncoder().encode(salt);
    MSG.fill(0, 0, 64);
    MSG.set(saltBytes, 0);

    for (let n = 0; ; ) {
      const sliceEnd = n + 8000;
      for (; n < sliceEnd; n++) {
        const h = hashWithNonce(saltBytes.length, n, DIGEST);
        let ok = true;
        for (let i = 0; i < fullBytes; i++) {
          if (h[i] !== targetBytes[i]) { ok = false; break; }
        }
        if (ok && bitRemainder > 0
            && (h[fullBytes] & lastMask) !== (targetBytes[fullBytes] & lastMask)) {
          ok = false;
        }
        if (ok) return n;
      }
      await yieldToUI();
    }
  }

  /**
   * 完整流程：取挑战 → 逐题求解 → 兑换令牌。
   *
   * @param {string} endpoint 形如 /api/captcha/cap/
   * @param {(progress:number)=>void} [onProgress] 0–100
   * @returns {Promise<{token:string, expires:number}>}
   */
  async function solve(endpoint, onProgress) {
    const res = await fetch(endpoint + 'challenge?wasm=0', { method: 'POST' });
    if (!res.ok) throw new Error('challenge http ' + res.status);
    const data = await res.json();
    if (!data || !data.challenge || !data.token) throw new Error('challenge 响应异常');

    const { c, s, d } = data.challenge;
    const solutions = new Array(c);
    for (let i = 1; i <= c; i++) {
      solutions[i - 1] = await solveOne(data.token, i, s, d);
      if (onProgress) onProgress(Math.round((i / c) * 90));
    }

    const redeem = await fetch(endpoint + 'redeem', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ token: data.token, solutions })
    });
    const result = await redeem.json().catch(() => ({}));
    if (!redeem.ok || !result.success || !result.token) {
      throw new Error(result.error || 'redeem 失败');
    }
    if (onProgress) onProgress(100);
    return { token: result.token, expires: result.expires };
  }

  window.NmCap = { solve, solveOne, prng, sha256Hex, fnv1a };
})();
