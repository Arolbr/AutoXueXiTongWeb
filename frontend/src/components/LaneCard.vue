<script setup lang="ts">
const props = defineProps<{
  name: string; title: string; ratio: number; done: number; fail: number;
  pending: number; detail: string; enabled?: boolean;
}>();
const on = () => props.enabled !== false;
</script>

<template>
  <div class="lane" :class="{ off: !on() }">
    <div class="head">
      {{ name }}
      <span v-if="!on()" class="tag">未启用</span>
    </div>
    <div class="title">{{ on() ? (title || "等待中") : "本次未勾选" }}</div>
    <div class="bar"><i :style="{ width: Math.round((on() ? ratio : 0) * 100) + '%' }" /></div>
    <div class="meta">
      <span>{{ Math.round((on() ? ratio : 0) * 100) }}%</span>
      <span>完成 {{ done }}</span>
      <span>失败 {{ fail }}</span>
      <span>待办 {{ pending }}</span>
    </div>
    <div class="detail">{{ on() ? detail : "" }}</div>
  </div>
</template>

<style scoped>
.lane { background: #141a24; border: 1px solid #222a37; border-radius: 10px; padding: 10px; min-height: 108px; }
.lane.off { opacity: .45; }
.head { font-size: 12px; color: #7f8b9e; display: flex; align-items: center; gap: 6px; }
.tag { font-size: 10px; padding: 1px 6px; border-radius: 8px; background: #232c3b; color: #8b98ab; }
.title { font-weight: 600; margin: 4px 0 8px; font-size: 13px; word-break: break-all; }
.bar { height: 6px; background: #1d2531; border-radius: 3px; overflow: hidden; }
.bar i { display: block; height: 100%; background: #2f6fed; transition: width .3s; }
.meta { display: flex; gap: 10px; font-size: 12px; color: #9aa6b8; margin-top: 8px; }
.detail { font-size: 12px; color: #6d7889; margin-top: 6px; min-height: 16px; word-break: break-word; }

@media (max-width: 720px) {
  .lane { padding: 9px; min-height: 96px; }
  .meta { flex-wrap: wrap; gap: 4px 10px; font-size: 11.5px; }
  .title { font-size: 12.5px; margin: 3px 0 7px; }
  .detail { font-size: 11.5px; }
}
</style>
