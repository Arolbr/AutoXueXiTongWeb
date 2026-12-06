<script setup lang="ts">
import { onMounted, ref } from "vue";
import { api } from "../api";

const content = ref("");
const configured = ref(false);
const msg = ref("");

async function load() {
  msg.value = "";
  try {
    const r = await api.config();
    content.value = r.content || "";
    configured.value = !!(r as any).configured;
  } catch (e: any) { msg.value = e.message; }
}

async function save() {
  msg.value = "";
  try { await api.saveConfig(content.value); await load(); msg.value = "已保存（仅你自己可见）"; }
  catch (e: any) { msg.value = e.message; }
}

onMounted(load);
</script>

<template>
  <section>
    <h2>我的配置</h2>
    <p class="tip">
      配置按用户独立存储，<strong>只属于你自己</strong>：别人看不到、也用不到你的
      <code>[ai] api_key</code>。建任务时只会使用这里的配置，服务端不接受"借用他人配置"。
    </p>
    <div class="row">
      <span class="badge" :class="{ ok: configured }">{{ configured ? "已配置" : "尚未配置" }}</span>
      <button @click="load">读取</button>
      <button class="primary" @click="save">保存</button>
      <span class="msg">{{ msg }}</span>
    </div>
    <textarea v-model="content" rows="22" class="mono"
      placeholder="粘贴你自己的 config.ini（含你自己的 [ai] api_key）" />
  </section>
</template>

<style scoped>
.row { display: flex; gap: 8px; align-items: center; margin-bottom: 10px; }
textarea { width: 100%; }
.msg { color: #7fd18b; font-size: 12px; }
.tip { color: #8b97a9; font-size: 13px; line-height: 1.7; }
.badge { font-size: 12px; padding: 2px 8px; border-radius: 10px; background: #3a2323; color: #ff9a9a; }
.badge.ok { background: #1e3326; color: #7fd18b; }
</style>
