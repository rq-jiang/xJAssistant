import { createApp, h, ref } from 'vue'
import App from './App.vue'
import './style.css'

// Give each login cycle its own state, including pending form and stream callbacks.
createApp({
  setup() {
    const cycle = ref(0)
    const notice = ref('')
    function resetSession(message) {
      notice.value = message
      cycle.value++
    }
    return () => h(App, { key: cycle.value, initialNotice: notice.value, onLogout: resetSession })
  },
}).mount('#app')
