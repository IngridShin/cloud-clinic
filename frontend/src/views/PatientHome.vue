<script setup>
defineProps({ guide: Boolean });
const emit = defineEmits(["navigate"]);
const services = [
  {id:"records", title:"我的预约", desc:"查看报到卡，办理退号或改约。", icon:"ticket"},
  {id:"ai", title:"AI 辅助选科", desc:"用一句话描述需求，参考选科建议。", icon:"spark"},
  {id:"people", title:"就诊人管理", desc:"管理常用就诊人和代办授权。", icon:"person"},
];
const steps = [
  ["查号与选科", "选择科室、院区和日期，查看可约时段。不确定科室时，可先使用 AI 辅助选科，再自行确认。"],
  ["核对并预约", "选择时段后，核对实际就诊人、院区、医生与费用，再确认预约。"],
  ["到院报到", "在「我的预约」打开报到卡，按指引到院。需要调整时，可在截止时间前按记录中的规则退号或改约。"]
];
</script>
<template>
  <div v-if="!guide" class="portal-front">
    <section class="portal-hero" aria-labelledby="patient-welcome">
      <div class="portal-copy">
        <p class="portal-kicker">患者服务</p>
        <h1 id="patient-welcome" tabindex="-1"><span>预约挂号与就诊</span></h1>
        <p class="portal-summary">先按科室查找号源。预约后，在「我的预约」查看报到卡或办理改约。</p>
        <div class="portal-actions">
          <button class="portal-primary" @click="emit('navigate','booking')">开始预约 <span aria-hidden="true">→</span></button>
          <button class="portal-link" @click="emit('navigate','guide')">了解就诊流程 <span aria-hidden="true">›</span></button>
        </div>
      </div>
      <figure class="portal-photo">
        <img src="/images/outpatient-reception.webp" width="1120" height="1120" alt="浅蓝灰色的门诊大厅，弧形接待台旁连着一条明亮的走廊。">
      </figure>
    </section>
    <section class="portal-service-panel" aria-labelledby="portal-service-heading">
      <h2 id="portal-service-heading">常用服务</h2>
      <div class="portal-services">
      <button v-for="s in services" :key="s.id" class="portal-service" :class="'portal-service-' + s.id" @click="emit('navigate',s.id)">
        <span class="portal-service-top">
          <svg viewBox="0 0 24 24" fill="none" aria-hidden="true">
            <g v-if="s.icon === 'ticket'"><path d="M8 4h8m-8.5 1H6.7A1.7 1.7 0 0 0 5 6.7v13A1.3 1.3 0 0 0 6.3 21h11.4a1.3 1.3 0 0 0 1.3-1.3v-13A1.7 1.7 0 0 0 17.3 5h-.8"/><rect x="8" y="2.5" width="8" height="5" rx="1.5"/><path d="M8.5 12h7m-7 4h5"/></g>
            <g v-else-if="s.icon === 'spark'"><path d="M10.5 3.5 12.8 10l6.2 2-6.2 2.4-2.3 6.1-2.2-6.1L2 12l6.3-2 2.2-6.5ZM18.5 2v5m-2.5-2.5h5"/></g>
            <g v-else><circle cx="12" cy="7.5" r="4"/><path d="M4.5 20v-1.2a7.5 7.5 0 0 1 15 0V20"/></g>
          </svg>
        </span>
        <span class="portal-service-name"><b>{{s.title}}</b><span aria-hidden="true">↗</span></span>
        <span class="portal-service-desc">{{s.desc}}</span>
      </button>
      </div>
    </section>
  </div>
  <section v-else class="portal-guide" aria-labelledby="guide-title">
    <div class="guide-heading">
      <h1 id="guide-title" tabindex="-1">就诊指南</h1>
      <p>第一次预约，从查询号源到到院报到，按以下三步办理。</p>
    </div>
    <ol><li v-for="(step,i) in steps" :key="step[0]"><span>0{{i+1}}</span><div><h2>{{step[0]}}</h2><p>{{step[1]}}</p></div></li></ol>
    <div class="portal-actions"><button class="portal-primary" @click="emit('navigate','booking')">开始预约 <span aria-hidden="true">→</span></button><button class="portal-link" @click="emit('navigate','')">返回首页</button></div>
  </section>
</template>
