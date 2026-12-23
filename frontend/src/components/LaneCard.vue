<script setup lang="ts">
const props = defineProps<{
  name: string; title: string; ratio: number; done: number; fail: number;
  pending: number; detail: string; enabled?: boolean; tone?: string;
}>();
const on = () => props.enabled !== false;
</script>

<template>
  <div class="lane" :class="[{ off: !on() }, tone ? `tone-${tone}` : '']">
    <div class="head">
      <span class="lane-name">{{ name }}</span>
      <span v-if="!on()" class="tag">未启用</span>
    </div>
    <div class="title">{{ on() ? (title || "等待中") : "本次未勾选" }}</div>
    <div class="bar"><i :style="{ width: Math.round((on() ? ratio : 0) * 100) + '%' }" /></div>
    <div class="meta">
      <span class="pct">{{ Math.round((on() ? ratio : 0) * 100) }}%</span>
      <span>完成 {{ done }}</span>
      <span>失败 {{ fail }}</span>
      <span>待办 {{ pending }}</span>
    </div>
    <div class="detail">{{ on() ? detail : "" }}</div>
  </div>
</template>

<style scoped>
.lane {
  --accent: #6aa8ff;
  --accent-soft: rgba(106, 168, 255, .15);
  position: relative; overflow: hidden;
  display: flex; flex-direction: column; box-sizing: border-box;
  background: linear-gradient(155deg, #182233 0%, #121a26 100%);
  border: 1px solid #263449; border-radius: 14px; padding: 13px 14px 12px 16px;
  height: 160px; min-height: 160px; max-height: 160px;
  transition: transform .18s ease, border-color .18s ease, box-shadow .18s ease;
}
.lane::before {
  content: ""; position: absolute; left: 0; top: 0; bottom: 0; width: 3px;
  background: linear-gradient(180deg, var(--accent), transparent 150%);
  opacity: .95;
}
.lane:hover { transform: translateY(-2px); border-color: #34475f; box-shadow: 0 12px 26px rgba(0, 0, 0, .24); }
.lane.off { opacity: .42; }
.lane.off:hover { transform: none; box-shadow: none; }
.lane.tone-video { --accent: #6aa8ff; --accent-soft: rgba(106, 168, 255, .16); }
.lane.tone-doc { --accent: #54d6c8; --accent-soft: rgba(84, 214, 200, .14); }
.lane.tone-quiz { --accent: #a98bff; --accent-soft: rgba(169, 139, 255, .15); }
.lane.tone-hw { --accent: #ffb86b; --accent-soft: rgba(255, 184, 107, .15); }

.head { display: flex; align-items: center; gap: 7px; font-size: 12px; color: #9fb0c8; font-weight: 500; letter-spacing: .3px; height: 18px; flex: 0 0 auto; overflow: hidden; white-space: nowrap; }
.head::before {
  content: ""; width: 7px; height: 7px; border-radius: 50%;
  background: var(--accent); box-shadow: 0 0 9px var(--accent); flex: 0 0 auto;
}
.lane-name { color: var(--accent); }
.tag { font-size: 10px; padding: 1px 7px; border-radius: 99px; background: var(--accent-soft); color: var(--accent); margin-left: 2px; }
.title {
  font-weight: 600; margin: 7px 0 9px; font-size: 13.5px; color: #edf3ff; line-height: 1.45;
  word-break: break-all; height: 2.9em; max-height: 2.9em; overflow: hidden; flex: 0 0 auto;
  display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical;
}
.bar { height: 7px; background: rgba(255, 255, 255, .07); border-radius: 99px; overflow: hidden; flex: 0 0 auto; }
.bar i { display: block; height: 100%; border-radius: inherit; background: linear-gradient(90deg, var(--accent), #b98cff); transition: width .35s ease; box-shadow: 0 0 10px var(--accent-soft); }
.meta { display: flex; flex-wrap: nowrap; align-items: baseline; gap: 4px 9px; height: 18px; overflow: hidden; white-space: nowrap; font-size: 12px; color: #93a3ba; margin-top: 9px; flex: 0 0 auto; }
.meta span { white-space: nowrap; }
.meta .pct { color: var(--accent); font-weight: 600; font-variant-numeric: tabular-nums; }
.detail { font-size: 12px; color: #7688a1; margin-top: 6px; height: 18px; max-height: 18px; line-height: 18px; overflow: hidden; white-space: nowrap; text-overflow: ellipsis; word-break: break-word; flex: 0 0 auto; }

@media (max-width: 720px) {
  .lane { padding: 11px 12px 10px 14px; height: 146px; min-height: 146px; max-height: 146px; border-radius: 13px; }
  .title { font-size: 12.5px; margin: 5px 0 7px; }
  .meta { gap: 4px 8px; font-size: 11.5px; height: 17px; margin-top: 8px; }
  .detail { font-size: 11.5px; margin-top: 5px; height: 17px; max-height: 17px; line-height: 17px; }
}
</style>
