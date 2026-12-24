<script setup>
import { ref, watch } from "vue";
const props = defineProps({ active: String, name: String, busy: Boolean, needsRelogin: Boolean });
const emit = defineEmits(["navigate", "logout", "relogin"]);
const expanded = ref(false);
const items = [["", "首页"], ["records", "我的预约"], ["people", "就诊人"], ["guide", "就诊指南"]];
function visit(to) { expanded.value = false; emit("navigate", to); }
watch(() => props.active, () => { expanded.value = false; });
</script>
<template>
  <header class="portal-header" @keydown.esc="expanded = false">
    <div class="portal-header-inner shell">
      <button class="portal-brand" aria-label="云脑诊疗，返回患者首页" @click="visit('')">
        <span class="portal-brand-icon" aria-hidden="true"><svg viewBox="0 0 24 24" fill="none"><path d="M7.5 17.5h9a3.5 3.5 0 0 0 .6-7 5.5 5.5 0 0 0-10.6-.9 4 4 0 0 0 1 7.9Z"/><path d="M12 10v5m-2.5-2.5h5"/></svg></span>
        <span class="portal-wordmark">门诊服务</span><span class="portal-brand-by">云脑诊疗</span>
      </button>
      <nav id="patient-nav" class="portal-nav" :class="{ 'is-open': expanded }" aria-label="患者服务导航">
        <button v-for="[key,label] in items" :key="key" :aria-current="active === key ? 'page' : undefined" @click="visit(key)">{{label}}</button>
        <button v-if="needsRelogin" class="portal-account-exit" @click="expanded = false; emit('relogin')">重新登录</button>
        <button class="portal-account-exit" :disabled="busy" @click="expanded = false; emit('logout')">退出登录</button>
      </nav>
      <button class="portal-book-top" :aria-current="active === 'booking' ? 'page' : undefined" @click="visit('booking')">预约挂号 <span aria-hidden="true">↗</span></button>
      <button type="button" class="portal-menu-button" :aria-expanded="expanded" aria-controls="patient-nav" :aria-label="expanded ? '收起患者导航菜单' : '打开患者导航菜单'" @click="expanded = !expanded"><svg viewBox="0 0 24 24" aria-hidden="true" fill="none"><path v-if="expanded" d="m6 6 12 12m0-12L6 18"/><path v-else d="M4 7h16M4 12h16M4 17h16"/></svg></button>
      <details class="portal-account" @keydown.esc="$event.currentTarget.open = false">
        <summary aria-label="查看当前账号与退出选项"><svg viewBox="0 0 24 24" aria-hidden="true" fill="none"><circle cx="12" cy="8" r="3.5"/><path d="M5.5 20v-1a6.5 6.5 0 0 1 13 0v1"/></svg></summary>
        <div><span>{{ name }}</span><button v-if="needsRelogin" @click="$event.currentTarget.closest('details').open = false; emit('relogin')">重新登录</button><button :disabled="busy" @click="emit('logout')">退出登录</button></div>
      </details>
    </div>
  </header>
</template>
