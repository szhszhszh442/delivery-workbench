<script setup lang="ts">
import { ref, watch } from 'vue'
import { useMutation, useQuery, useQueryClient } from '@tanstack/vue-query'
import { useRoute, useRouter } from 'vue-router'
import { getCurrentUser, login, logout } from '@/features/auth/api'
import LoginForm from '@/pages/login/LoginForm.vue'
import { ApiError, describeApiError } from '@/shared/api/http'
import DirectoryView from '@/views/DirectoryView.vue'

const route = useRoute()
const router = useRouter()
const cache = useQueryClient()
const sessionKey = ['session'] as const
const session = useQuery({
  queryKey: sessionKey,
  queryFn: async ({ signal }) => {
    try {
      return await getCurrentUser(signal)
    } catch (failure) {
      if (failure instanceof ApiError && failure.status === 401) return null
      throw failure
    }
  },
  staleTime: Infinity,
})

const entry = { name: 'work-execution' }

function loginDestination() {
  const next = route.query.next
  if (typeof next !== 'string' || !next.startsWith('/') || next.startsWith('//') || next.includes('\\')) {
    return entry
  }
  const target = router.resolve(next)
  return target.name !== 'login' && target.name !== 'not-found' && target.matched.length ? target.fullPath : entry
}

watch([session.data, () => route.name], ([user, name]) => {
  if (user === null && name !== 'login') {
    void router.replace({ name: 'login', query: { next: route.fullPath } })
  } else if (user && name === 'login') {
    void router.replace(loginDestination())
  }
}, { immediate: true })

function expireSession() {
  const otherQueries = { predicate: (query: { queryKey: readonly unknown[] }) => query.queryKey[0] !== sessionKey[0] }
  void cache.cancelQueries(otherQueries)
  cache.removeQueries(otherQueries)
  cache.setQueryData(sessionKey, null)
}

const signInError = ref('')
const signingIn = useMutation({
  gcTime: 0,
  mutationFn: ({ loginName, password }: { loginName: string; password: string }) => login(loginName, password),
  onMutate: () => { signInError.value = '' },
  onSuccess: (user) => cache.setQueryData(sessionKey, user),
  onError: (failure) => { signInError.value = describeApiError(failure) },
  onSettled: () => {
    // The credentials belong to the form, not the mutation cache.
    signingIn.reset()
  },
})

const signingOut = useMutation({
  mutationFn: logout,
  onSuccess: expireSession,
  onError: (failure) => { if (failure instanceof ApiError && failure.status === 401) expireSession() },
})
</script>

<template>
  <main v-if="session.isPending.value || (session.data.value && route.name === 'login')" class="session-state">
    <p role="status">正在恢复会话…</p>
  </main>
  <main v-else-if="session.isError.value" class="session-state">
    <p role="alert">{{ describeApiError(session.error.value) }}</p>
    <button type="button" @click="session.refetch()">重试连接</button>
  </main>
  <DirectoryView
    v-else-if="session.data.value" :key="session.data.value.id" :user="session.data.value"
    :signing-out="signingOut.isPending.value" :logout-error="signingOut.error.value ? describeApiError(signingOut.error.value) : ''"
    @logout="signingOut.mutate()" @session-expired="expireSession"
  />
  <LoginForm v-else :submitting="signingIn.isPending.value" :error="signInError"
    @submit="(loginName, password) => signingIn.mutate({ loginName, password })" />
</template>

<style scoped>
.session-state { display: grid; min-height: 100dvh; place-content: center; padding: var(--space-4); }
</style>
