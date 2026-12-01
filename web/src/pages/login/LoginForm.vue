<script setup lang="ts">
import { ref } from 'vue'
import { PanelsTopLeft } from 'lucide-vue-next'

defineProps<{ submitting: boolean; error: string }>()
const emit = defineEmits<{ submit: [loginName: string, password: string] }>()
const loginName = ref('')
const password = ref('')
</script>

<template>
  <main class="login">
    <section class="login-panel" aria-labelledby="login-title">
      <div class="identity"><PanelsTopLeft :size="20" aria-hidden="true" /> 项目交付协作平台</div>
      <h1 id="login-title">登录工作台</h1>
      <form @submit.prevent="emit('submit', loginName.trim(), password)">
        <label>账号
          <input v-model="loginName" name="username" autocomplete="username" maxlength="64"
            autocapitalize="none" spellcheck="false" required>
        </label>
        <label>密码
          <input v-model="password" name="password" type="password" autocomplete="current-password" required>
        </label>
        <p v-if="error" role="alert">{{ error }}</p>
        <button data-variant="primary" :disabled="submitting || !loginName.trim()">
          {{ submitting ? '正在登录…' : '登录' }}
        </button>
      </form>
    </section>
  </main>
</template>

<style scoped>
.login { display: grid; min-height: 100dvh; place-items: center; padding: var(--space-4); }
.login-panel {
  width: min(100%, 27rem);
  padding: var(--space-6);
  background: var(--color-surface);
  border: 1px solid var(--color-divider);
  border-radius: var(--radius-overlay);
}
.identity { display: flex; align-items: center; gap: var(--space-2); color: var(--color-accent); }
h1 { margin: var(--space-5) 0; font-size: 1.5rem; }
form, label { display: grid; gap: var(--space-2); }
form { gap: var(--space-4); }
label { font-weight: 600; }
input { min-height: 2.75rem; font-weight: 400; }
button { min-height: 2.75rem; font-weight: 600; }
p { margin: 0; }
</style>
