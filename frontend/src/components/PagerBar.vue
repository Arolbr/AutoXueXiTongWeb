<script setup lang="ts">
const props = defineProps<{ page: number; pageCount: number; total?: number }>();
const emit = defineEmits<{ (e: "update:page", v: number): void }>();
function go(p: number) { emit("update:page", Math.min(Math.max(1, p), Math.max(1, props.pageCount))); }
</script>

<template>
  <div v-if="pageCount > 1" class="pager-bar">
    <button type="button" :disabled="page <= 1" @click="go(1)">首页</button>
    <button type="button" :disabled="page <= 1" @click="go(page - 1)">上一页</button>
    <span class="pager-info">第 {{ page }} / {{ pageCount }} 页<span v-if="total !== undefined"> · 共 {{ total }} 条</span></span>
    <button type="button" :disabled="page >= pageCount" @click="go(page + 1)">下一页</button>
    <button type="button" :disabled="page >= pageCount" @click="go(pageCount)">末页</button>
  </div>
</template>

<style scoped>
.pager-bar { display: flex; align-items: center; justify-content: center; gap: 8px; margin: 10px 0 16px; flex-wrap: wrap; font-size: 12.5px; color: #8d9bb0; }
.pager-bar button { padding: 5px 11px; min-height: 0; font-size: 12px; border-radius: 8px; }
.pager-info { padding: 0 6px; color: #a7b6ca; white-space: nowrap; }
</style>
