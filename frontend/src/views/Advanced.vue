<script setup lang="ts">
import { onMounted, ref } from "vue";
import { api } from "../api";

interface Field { key: string; section: string; label: string; type: string; def: any; options?: any[]; help?: string; }

const fields = ref<Field[]>([]);
const values = ref<Record<string, any>>({});
const msg = ref("");
const busy = ref(false);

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

onMounted(async () => { await load(); });
</script>

<template>
  <section class="adv">
    <h2>人脸核验（自动通过）</h2>
    <div class="card face-paused" aria-disabled="true">
      <div class="face-head">
        <h3>人脸视频</h3>
        <span class="pill off">已暂停</span>
      </div>
      <div class="facrow disabled">
        <label class="upload disabled">
          选择照片 / 视频 / .y4m
          <input type="file" accept="image/*,video/*,.y4m" disabled />
        </label>
        <button class="danger" disabled>删除</button>
      </div>
      <p class="pause-note">因为部分原因, 人脸自动核验功能暂停使用, 需要人脸核验的课程请自行处理</p>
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

/* ------------------------------------------------------------ 人脸核验暂停 ---- */
.face-paused { opacity: .86; border-style: dashed; }
.face-head { display: flex; align-items: center; gap: 8px; margin-bottom: 10px; }
.face-head h3 { margin: 0; }
.pill { display: inline-flex; align-items: center; padding: 2px 9px; border-radius: 99px; font-size: 11px; font-weight: 500; }
.pill.off { color: #ffd166; background: rgba(255, 209, 102, .12); border: 1px solid rgba(255, 209, 102, .28); }
.facrow { display: flex; align-items: center; flex-wrap: wrap; gap: 10px; margin-bottom: 10px; }
.upload {
  display: inline-flex; align-items: center; gap: 8px; padding: 8px 13px;
  border: 1px solid var(--line); border-radius: 10px; background: #1b2331;
  color: var(--muted); font-size: 13px;
}
.upload input { display: none; }
.upload.disabled, .danger:disabled { opacity: .45; cursor: not-allowed; pointer-events: none; }
.danger { font-size: 12px; padding: 6px 12px; border-color: #7a2c2c; color: #ff9a9a; background: rgba(122,44,44,.16); }
.pause-note {
  margin: 0; padding: 10px 12px; border-radius: 10px;
  color: #ffd166; background: rgba(255, 209, 102, .08);
  border: 1px solid rgba(255, 209, 102, .24);
  font-size: 13px; line-height: 1.65;
}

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
