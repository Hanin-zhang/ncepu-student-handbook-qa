import { createApp } from 'vue'
import { createPinia } from 'pinia'
import App from './App.vue'
import router from './router'
import { setUnauthorizedHandler } from './api/client'
import './styles/main.css'

const app = createApp(App)
app.use(createPinia())
app.use(router)

// 任何接口返回 1002 都回到令牌页（真实登录页未实现）
setUnauthorizedHandler(() => {
  router.replace({ name: 'login', query: { redirect: router.currentRoute.value.fullPath } })
})

app.mount('#app')
