<script setup>
import { useId } from 'vue'
defineProps({ areas: Array, color: String })
const gradient = 'series-' + useId()
</script>

<template>
  <g aria-hidden="true" pointer-events="none">
    <defs>
      <linearGradient :id="gradient" x1="0" x2="0" y1="0" y2="1">
        <stop :stop-color="color" stop-opacity=".22" />
        <stop offset="100%" :stop-color="color" stop-opacity=".015" />
      </linearGradient>
    </defs>
    <polygon v-for="(area,i) in areas" :key="i" :points="area" :fill="'url(#'+gradient+')'" />
  </g>
</template>
