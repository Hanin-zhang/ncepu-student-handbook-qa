import { createRouter, createWebHistory } from 'vue-router'
import { useAuthStore } from '@/stores/auth'

const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/', redirect: '/chat' },
    { path: '/handbook', name: 'home', component: () => import('@/views/HomeView.vue'), meta: { public: true } },
    { path: '/login', name: 'login', component: () => import('@/views/LoginView.vue'), meta: { public: true } },
    { path: '/chat', name: 'chat', component: () => import('@/views/ChatView.vue') },
    {
      path: '/admin',
      component: () => import('@/components/AppShell.vue'),
      meta: { admin: true },
      children: [
        { path: '', redirect: '/admin/documents' },
        { path: 'documents', name: 'admin-documents', component: () => import('@/views/admin/DocumentsView.vue') },
        { path: 'banned-words', name: 'admin-words', component: () => import('@/views/admin/BannedWordsView.vue') },
        { path: 'chat-logs', name: 'admin-chat-logs', component: () => import('@/views/admin/ChatLogsView.vue') },
        { path: 'reviews', name: 'admin-reviews', component: () => import('@/views/admin/ReviewsView.vue'), meta: { review: true } },
        { path: 'feedback', name: 'admin-feedback', component: () => import('@/views/admin/FeedbackView.vue') },
        { path: 'audit-logs', name: 'admin-audit-logs', component: () => import('@/views/admin/AuditLogsView.vue') },
        { path: 'health', name: 'admin-health', component: () => import('@/views/admin/HealthView.vue') }
      ]
    },
    { path: '/forbidden', name: 'forbidden', component: () => import('@/views/ForbiddenView.vue') },
    { path: '/:pathMatch(.*)*', redirect: '/chat' }
  ]
})

router.beforeEach(async (to) => {
  if (to.meta.public) return true
  const auth = useAuthStore()
  if (!auth.isAuthed) return { name: 'login', query: { redirect: to.fullPath } }
  try {
    await auth.fetchMe()
  } catch {
    return { name: 'login', query: { redirect: to.fullPath } }
  }
  if (to.meta.review ? !auth.canReview : to.meta.admin && !auth.isAdmin) return { name: 'forbidden' }
  return true
})

export default router
