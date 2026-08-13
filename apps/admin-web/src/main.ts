import { createApp } from 'vue'
import { createPinia } from 'pinia'
import { createWebHistory } from 'vue-router'
import ElementPlus from 'element-plus'
import 'element-plus/dist/index.css'

import App from './App.vue'
import { createAppRouter } from './router'
import './styles/index.css'

const app = createApp(App)
const pinia = createPinia()
const router = createAppRouter(createWebHistory(import.meta.env.BASE_URL))

app.use(pinia)
app.use(router)
app.use(ElementPlus)
app.mount('#app')
