<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import { axiosInstance } from "@halo-dev/api-client";

type OAuthBinding = {
  apiVersion: "oauthregister.plugin.halo.local/v1alpha1";
  kind: "OAuthBinding";
  metadata: {
    name: string;
    creationTimestamp?: string;
  };
  spec: {
    haloUsername: string;
    oauthUserId?: number | null;
    oauthUsername: string;
    realName?: string | null;
    boundAt?: string | null;
  };
};

type ListResult<T> = {
  items: T[];
  page: number;
  size: number;
  total: number;
};

const BASE_PATH = "/apis/oauthregister.plugin.halo.local/v1alpha1/oauthbindings";

const loading = ref(false);
const errorMessage = ref("");
const successMessage = ref("");
const bindings = ref<OAuthBinding[]>([]);

const hasData = computed(() => bindings.value.length > 0);

const showBindDialog = ref(false);
const binding = ref(false);
const bindError = ref("");
const bindForm = ref({ haloUsername: "", oauthUsername: "", realName: "" });

async function loadBindings() {
  loading.value = true;
  errorMessage.value = "";
  try {
    const { data } = await axiosInstance.get<ListResult<OAuthBinding>>(BASE_PATH, {
      params: { size: 0, sort: "metadata.creationTimestamp,desc" },
    });
    bindings.value = data.items ?? [];
  } catch (e: unknown) {
    errorMessage.value = "读取对照表失败，请确认插件已启用且账号有权限";
  } finally {
    loading.value = false;
  }
}

function openBindDialog() {
  bindError.value = "";
  bindForm.value = { haloUsername: "", oauthUsername: "", realName: "" };
  showBindDialog.value = true;
}

function closeBindDialog() {
  if (binding.value) {
    return;
  }
  showBindDialog.value = false;
}

async function submitBind() {
  bindError.value = "";
  successMessage.value = "";
  const halo = bindForm.value.haloUsername.trim();
  const oauth = bindForm.value.oauthUsername.trim();
  if (!halo || !oauth) {
    bindError.value = "Halo 用户名与账号站用户名都不能为空";
    return;
  }
  binding.value = true;
  try {
    const params = new URLSearchParams({
      haloUsername: halo,
      oauthUsername: oauth,
      realName: bindForm.value.realName.trim(),
    });
    const headers: Record<string, string> = { Accept: "application/json" };
    const csrf = document.cookie.match(/(?:^|;\s*)(?:XSRF-TOKEN|CSRF-TOKEN)=([^;]+)/);
    if (csrf) {
      headers["X-XSRF-TOKEN"] = decodeURIComponent(csrf[1]);
    }
    const resp = await fetch(`/oauth-bindings/bind?${params.toString()}`, {
      method: "POST",
      headers,
      credentials: "same-origin",
    });
    let data: { ok?: boolean; message?: string } = {};
    try {
      data = await resp.json();
    } catch (e: unknown) {
      data = {};
    }
    if (data.ok) {
      showBindDialog.value = false;
      successMessage.value = data.message || "绑定成功";
      await loadBindings();
    } else {
      bindError.value = data.message || `绑定失败（HTTP ${resp.status}），请重试`;
    }
  } catch (e: unknown) {
    bindError.value = "网络错误，请重试";
  } finally {
    binding.value = false;
  }
}

function formatDate(value?: string | null) {
  if (!value) {
    return "-";
  }
  return new Date(value).toLocaleString();
}

onMounted(loadBindings);
</script>

<template>
  <div class="oauth-page">
    <section class="oauth-card oauth-card--split">
      <div>
        <h2 class="oauth-title">OAuth 注册对照表</h2>
        <p class="oauth-sub">
          注册前必须先在账号站（NM Account）完成 OAuth 身份验证；验证通过并注册成功后，
          此处自动记录 Halo 账户与 OAuth 账户的对应关系。一对一绑定，一个账号站账户只能注册一个博客账号。
        </p>
      </div>
      <div class="oauth-actions">
        <button class="oauth-button" :disabled="loading" @click="loadBindings">
          {{ loading ? "刷新中..." : "刷新列表" }}
        </button>
        <button class="oauth-button oauth-button--primary" @click="openBindDialog">
          手动绑定
        </button>
      </div>
    </section>

    <transition name="oauth-slide">
      <p v-if="errorMessage" class="oauth-feedback oauth-feedback--error">{{ errorMessage }}</p>
    </transition>
    <transition name="oauth-slide">
      <p v-if="successMessage" class="oauth-feedback oauth-feedback--ok">{{ successMessage }}</p>
    </transition>

    <section class="oauth-card">
      <div v-if="!hasData && !loading" class="oauth-empty">
        暂无对照记录。用户通过 OAuth 验证并完成注册后会自动生成，也可点“手动绑定”给老账号补建。
      </div>

      <div v-else class="oauth-table-wrap">
        <table class="oauth-table">
          <thead>
            <tr>
              <th>Halo 用户名</th>
              <th>账号站用户名</th>
              <th>账号站用户 ID</th>
              <th>真实姓名</th>
              <th>绑定时间</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="item in bindings" :key="item.metadata.name">
              <td class="oauth-strong">{{ item.spec.haloUsername }}</td>
              <td>{{ item.spec.oauthUsername }}</td>
              <td>{{ item.spec.oauthUserId ?? "-" }}</td>
              <td>{{ item.spec.realName || "-" }}</td>
              <td>{{ formatDate(item.spec.boundAt) }}</td>
            </tr>
          </tbody>
        </table>
      </div>

      <p class="oauth-meta" v-if="hasData">
        共 {{ bindings.length }} 条对照记录 · 数据存储于 Halo 扩展
        oauthregister.plugin.halo.local/oauthbindings
      </p>
    </section>

    <div v-if="showBindDialog" class="oauth-modal-mask" @click.self="closeBindDialog">
      <div class="oauth-modal" role="dialog" aria-modal="true">
        <h3 class="oauth-modal-title">手动绑定</h3>
        <p class="oauth-modal-hint">
          给门禁上线前已注册的 Halo 账号补建对照记录。绑定后该账号站账户不能再注册新的博客账号。
        </p>

        <label class="oauth-field">
          <span>Halo 用户名</span>
          <input v-model="bindForm.haloUsername" placeholder="例如 nmkangaroo" />
        </label>
        <label class="oauth-field">
          <span>账号站用户名（NM Account）</span>
          <input v-model="bindForm.oauthUsername" placeholder="账号站登录用户名" />
        </label>
        <label class="oauth-field">
          <span>真实姓名（可选）</span>
          <input v-model="bindForm.realName" placeholder="用于展示" />
        </label>

        <p v-if="bindError" class="oauth-modal-error">{{ bindError }}</p>

        <div class="oauth-modal-foot">
          <button class="oauth-button" :disabled="binding" @click="closeBindDialog">取消</button>
          <button class="oauth-button oauth-button--primary" :disabled="binding" @click="submitBind">
            {{ binding ? "绑定中..." : "确认绑定" }}
          </button>
        </div>
      </div>
    </div>
  </div>
</template>
