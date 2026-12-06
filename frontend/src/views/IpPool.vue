<script setup lang="ts">
import { onMounted, ref } from "vue";
import { api } from "../api";

const nodes = ref<any[]>([]);
const endpoint = ref("");
const provider = ref("vps");
const error = ref("");

async function refresh() {
  try { nodes.value = await api.ips(); } catch (e: any) { error.value = e.message; }
}

async function del(n: any) {
  if (!confirm(`确定删除 ${n.endpoint}？`)) return;
  error.value = "";
  try { await api.delIp(n.id); await refresh(); }
  catch (e: any) { error.value = e.message; }
}

async function add() {
  error.value = "";
  try { await api.addIp(endpoint.value, provider.value); endpoint.value = ""; await refresh(); }
  catch (e: any) { error.value = e.message; }
}

onMounted(refresh);
</script>

<template>
  <section>
    <h2>IP 池</h2>
    <div class="form">
      <input v-model="endpoint" placeholder="http://ip:port 或 socks5://ip:port" />
      <input v-model="provider" placeholder="provider（vps / residential）" />
      <button class="primary" @click="add">添加</button>
      <p v-if="error" class="err">{{ error }}</p>
    </div>
    <table>
      <thead><tr><th>ID</th><th>出口</th><th>供应商</th><th>状态</th><th>任务</th><th>strike</th><th></th></tr></thead>
      <tbody>
        <tr v-for="n in nodes" :key="n.id">
          <td>#{{ n.id }}</td>
          <td class="mono">{{ n.endpoint }}</td>
          <td>{{ n.provider }}</td>
          <td>{{ n.state }}</td>
          <td>{{ n.leasedBy || "-" }}</td>
          <td>{{ n.strike }}</td>
          <td><button class="danger" @click="del(n)">删除</button></td>
        </tr>
      </tbody>
    </table>
  </section>
</template>

<style scoped>
.form { display: flex; gap: 8px; margin-bottom: 18px; }
.err { color: #ff6b6b; font-size: 12px; }
.danger { border-color: #7a2c2c; color: #ff9a9a; font-size: 12px; padding: 4px 10px; }
.danger:hover { background: #3a1f1f; }
</style>
