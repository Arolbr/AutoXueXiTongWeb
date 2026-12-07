<script setup lang="ts">
import { computed, onMounted, ref } from "vue";

const QUOTES = [
  "青丝白发一瞬间，年华老去向谁言。春风若有怜花意，可否许我再少年。为何花有重开日，人却从无再少年。",
  "城南小陌又逢春，只见梅花不见人。年年岁岁花相似，岁岁年年人不同。花开花落终有时，相逢相聚本无意。相逢已是上上签，何必相思煮余年。",
  "纵你阅人何其多，再无一人恰似我。胸中自有青山在，何必随人看桃花。随富随贫且欢乐，不开口笑是痴人。",
  "如果不能互道晚安，那就 sleep on time。",
  "因你而雀跃的心，是你赠予我最宝贵的礼物。",
  "有人说当速度超越光速，那么就可以跨越时空，改变过去，窥视未来。"
];

const props = defineProps<{ compact?: boolean }>();

const idx = ref(0);
const text = computed(() => QUOTES[idx.value]);
const scroll = computed(() => text.value.length > 18);
// 速度：每字 0.42 秒，最短 14 秒，最长 40 秒
const duration = computed(() => Math.min(40, Math.max(14, text.value.length * 0.42)));

onMounted(() => {
  // 同一页面里的多个实例共用一句；刷新页面才换
  const w = window as any;
  if (typeof w.__quoteIdx !== "number") {
    w.__quoteIdx = Math.floor(Math.random() * QUOTES.length);
  }
  idx.value = w.__quoteIdx;
});
</script>

<template>
  <div class="quote" :class="{ compact: props.compact }">
    <div class="mask">
      <div v-if="!scroll" class="still">
        <span class="text">{{ text }}</span>
      </div>
      <div v-else class="track" :style="{ animationDuration: duration + 's' }">
        <!-- 两段完全相同的副本：轨道整体左移 50% = 正好一整段，无缝衔接 -->
        <div class="copy"><span class="text">{{ text }}</span></div>
        <div class="copy"><span class="text">{{ text }}</span></div>
      </div>
    </div>
  </div>
</template>

<style scoped>
.quote { padding: 10px 18px 6px; }
.quote.compact { padding: 0; max-width: 320px; }
.quote.compact .mask { padding: 4px 10px; border-radius: 8px; }
.quote.compact .text { font-size: 11.5px; letter-spacing: 1px; }
.quote.compact .copy { padding-right: 90px; }
.mask {
  overflow: hidden;
  border-radius: 12px;
  padding: 10px 14px;
  background: linear-gradient(90deg, rgba(79,124,247,.07), rgba(154,108,255,.07));
  border: 1px solid rgba(120,140,190,.14);
}
.still { text-align: center; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }

.track {
  display: flex;
  width: max-content;
  animation-name: marquee;
  animation-timing-function: linear;
  animation-iteration-count: infinite;
  will-change: transform;
}
.copy {
  display: inline-flex;
  align-items: center;
  /* 段末留白：一段结束后空出一大截再接下一段 */
  padding-right: 160px;
  white-space: nowrap;
}
.text {
  font-size: 13.5px;
  letter-spacing: 2px;
  font-family: "Noto Serif SC", "Songti SC", "SimSun", serif;
  background: linear-gradient(92deg, #9db6ff, #d3b6ff 45%, #9fe6d0 90%);
  -webkit-background-clip: text;
  background-clip: text;
  color: transparent;
  text-shadow: 0 0 18px rgba(140,160,255,.12);
}

@keyframes marquee {
  from { transform: translate3d(0, 0, 0); }
  to   { transform: translate3d(-50%, 0, 0); }
}

@media (max-width: 720px) {
  .quote.compact { display: none; }
  .quote { padding: 8px 10px 4px; }
  .mask { padding: 8px 10px; }
  .text { font-size: 12.5px; letter-spacing: 1.2px; }
  .copy { padding-right: 120px; }
}
</style>
