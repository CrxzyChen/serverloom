import { ref, watch } from 'vue'

// Keep presentation preferences independent of the server vault and the
// Copilot workspace. Recovery mode uses the same palette, without loading either.
const key = 'nodetern.appearance.v1'
let saved = {}
try { saved = JSON.parse(localStorage.getItem(key)) || {} } catch { /* Storage can be disabled. */ }
export const dark = ref(saved.theme !== 'light')
export const solid = ref(saved.solid === true)

function apply() {
  const root = document.documentElement
  root.dataset.veil = 'node'
  root.dataset.vSize = 'pc'
  root.dataset.vTheme = dark.value ? 'dark' : 'light'
  root.toggleAttribute('data-v-solid', solid.value)
}
apply()
watch([dark, solid], () => {
  apply()
  try { localStorage.setItem(key, JSON.stringify({ theme: document.documentElement.dataset.vTheme, solid: solid.value })) }
  catch { /* Keep the selected appearance for this window. */ }
}, { flush: 'sync' })
