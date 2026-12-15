import { createApp } from 'vue'
import App from './App.vue'
import BackupCenter from './components/BackupCenter.vue'
import './style.css'
import './markdown.css'
import './workbench.css'
const recovery = location.hash === '#recovery'
createApp(recovery ? BackupCenter : App, recovery ? { isolated:true } : null).mount('#app')
