<script setup lang="ts">
import { onMounted, ref } from "vue";
import { api } from "../api";

interface Field { key: string; section: string; label: string; type: string; def: any; options?: any[]; help?: string; }

const fields = ref<Field[]>([]);
const values = ref<Record<string, any>>({});
const msg = ref("");
const busy = ref(false);

// ---- 人脸视频 ----
const face = ref<{ configured: boolean; path: string }>({ configured: false, path: "" });
const faceMsg = ref("");
const faceBusy = ref(false);

async function loadFace() {
  try { face.value = await api.faceStatus(); } catch { /* 忽略 */ }
}

async function onFacePick(e: Event) {
  const inp = e.target as HTMLInputElement;
  const f = inp.files?.[0];
  inp.value = "";
  if (!f) return;
  faceBusy.value = true;
  faceMsg.value = "上传并转码中（照片约需 5~10 秒）…";
  try {
    const r = await api.faceUpload(f);
    faceMsg.value = `已配置：${r.sizeMB} MB`;
    await loadFace();
  } catch (err: any) {
    faceMsg.value = err.message;
  } finally {
    faceBusy.value = false;
  }
}

async function clearFace() {
  if (!confirm("删除已配置的人脸视频？")) return;
  faceBusy.value = true;
  try { await api.faceClear(); faceMsg.value = "已删除"; await loadFace(); }
  catch (err: any) { faceMsg.value = err.message; }
  finally { faceBusy.value = false; }
}

async function load() {
  busy.value = true;
  try {
    fields.value = await api.settingsSchema();
    const cur: any = await api.settings();
    const adv = cur.adv || {};
    const v: Record<string, any> = {};
    for (const f of fields.value) {
      v[f.key] = adv[f.key] !== undefined ? adv[f.key] : f.def;
    }
    values.value = v;
  } catch (e: any) {
    msg.value = e.message;
  } finally {
    busy.value = false;
  }
}

async function save() {
  msg.value = "保存中…";
  try {
    await api.settingsSave(values.value);
    msg.value = "已保存（只影响你自己的任务）";
    // 背景图可能刚被改成 yppp / none：让 App 立即换一张
    const src = values.value["ui.background"];
    if (typeof src === "string" && src) {
      localStorage.setItem("bg_source", src);
      window.dispatchEvent(new Event("superstar:bg"));
    }
  } catch (e: any) {
    msg.value = e.message;
  }
}

function groups() {
  const g: Record<string, Field[]> = {};
  for (const f of fields.value) (g[f.section] ||= []).push(f);
  return g;
}

onMounted(async () => { await load(); await loadFace(); });
</script>

<template>
  <section class="adv">
    <h2>人脸核验（自动通过）</h2>
    <div class="card">
      <h3>人脸视频</h3>
      <div class="facrow">
        <span class="pill" :class="face.configured ? 'on' : 'off'">
          {{ face.configured ? "已配置" : "未配置（走人工）" }}
        </span>
        <label class="upload">
          选择照片 / 视频 / .y4m
          <input type="file" accept="image/*,video/*,.y4m" @change="onFacePick" :disabled="faceBusy" />
        </label>
        <button v-if="face.configured" class="danger" @click="clearFace" :disabled="faceBusy">删除</button>
      </div>
      <p class="help">
        上传一张本人正脸照即可（自动转成 Chrome 假摄像头用的 Y4M）。文件只存在你自己账号下，不会共享。
      </p>
      <p class="help" v-if="faceMsg">{{ faceMsg }}</p>
      <p class="help" v-if="face.configured">路径：{{ face.path }}</p>
    </div>

    <h2>高级设置</h2>
    <p class="hint">不改也没关系——默认值就是大多数人用的。这里只是把 config.ini 里的可调项搬上来。</p>

    <div v-for="(list, section) in groups()" :key="section" class="card">
      <h3>{{ section }}</h3>
      <div class="rows">
        <div v-for="f in list" :key="f.key" class="row">
          <div class="label">
            <div>{{ f.label }}</div>
            <div class="help">{{ f.help }}</div>
            <div v-if="f.key === 'video.playback_rate' && values['video.engine'] === 'api'" class="help lock">
              接口模式下倍速已锁死 1.0x（服务端按真实时间校验进度，倍速会被判异常）
            </div>
          </div>
          <div class="ctrl">
            <label v-if="f.type === 'bool'" class="switch">
              <input type="checkbox" v-model="values[f.key]" /><span></span>
            </label>
            <select v-else-if="f.type === 'select'" v-model.number="values[f.key]"
                    :disabled="f.key === 'video.playback_rate' && values['video.engine'] === 'api'">
              <option v-for="o in f.options" :key="String(o)" :value="o">{{ o }}</option>
            </select>
            <input v-else-if="f.type === 'number'" type="number" v-model.number="values[f.key]" step="any" />
            <input v-else v-model="values[f.key]" />
          </div>
        </div>
      </div>
    </div>

    <div class="bar">
      <span class="msg">{{ msg }}</span>
      <button @click="load" :disabled="busy">重新读取</button>
      <button class="primary" @click="save" :disabled="busy">保存</button>
    </div>
  </section>
</template>

<style scoped>
.adv { max-width: 860px; }
.card { background: #141a24; border: 1px solid #222a37; border-radius: 14px; padding: 16px; margin-bottom: 14px; }
.card h3 { margin: 0 0 10px; font-size: 14px; color: #9fb0c8; }
.row { display: flex; gap: 16px; align-items: center; padding: 8px 0; border-bottom: 1px dashed #1d2430; }
.row:last-child { border-bottom: none; }
.label { flex: 1; }
.help { color: #6d7889; font-size: 12px; margin-top: 2px; }
.help.lock { color: #e8a33d; }
.ctrl { width: 220px; display: flex; justify-content: flex-end; }
.ctrl input[type="number"], .ctrl select, .ctrl input[type="text"] { width: 160px; }
.switch input { display: none; }
.switch span { display: inline-block; width: 42px; height: 22px; border-radius: 999px; background: #2b3240; position: relative; cursor: pointer; transition: .15s; }
.switch span::after { content: ""; position: absolute; top: 3px; left: 3px; width: 16px; height: 16px; border-radius: 50%; background: #8b97a9; transition: .15s; }
.switch input:checked + span { background: #2f6fed; }
.switch input:checked + span::after { left: 23px; background: #fff; }
.bar { display: flex; gap: 10px; justify-content: flex-end; align-items: center; }
.msg { color: #7fd18b; font-size: 12px; }
.hint { color: #7f8b9e; font-size: 12px; }

/* ------------------------------------------------------------ 手机断点 ---- */
@media (max-width: 720px) {
  .card { padding: 14px; border-radius: 12px; margin-bottom: 12px; }
  /* 标签在上、控件在下：窄屏里横排只会互相挤 */
  .row { flex-direction: column; align-items: stretch; gap: 8px; padding: 10px 0; }
  .label { flex: none; }
  .ctrl { width: 100%; justify-content: stretch; }
  .ctrl input, .ctrl select { width: 100% !important; }
  .bar { flex-wrap: wrap; }
  .bar .msg { flex: 1 1 100%; }
  .bar button { flex: 1; }
}
</style>
