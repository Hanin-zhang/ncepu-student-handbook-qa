import { createApp } from 'vue'
import { createPinia } from 'pinia'
import App from './App.vue'
import router from './router'
import { setUnauthorizedHandler } from './api/client'
import './styles/main.css'
import { useAuthStore } from './stores/auth'

const app = createApp(App)
app.use(createPinia())
app.use(router)

setUnauthorizedHandler((message) => {
  useAuthStore().clearLogin()
  window.alert(message && message !== '未认证' ? message : '登录已过期，请重新登录')
  if (router.currentRoute.value.name === 'login') return
  router.replace({ name: 'login', query: { redirect: router.currentRoute.value.fullPath } })
})

app.mount('#app')
