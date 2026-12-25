<script setup lang="ts">
import { onMounted, ref } from "vue";
import { api } from "../api";

interface Field { key: string; section: string; label: string; type: string; def: any; options?: any[]; help?: string; }

const fields = ref<Field[]>([]);
const values = ref<Record<string, any>>({});
const msg = ref("");
const busy = ref(false);

// ---- AI 答题配置（从向导弹窗搬到这里，可随时查看/修改） ----
const aiConfigured = ref(false);
const aiMasked = ref("");
const aiModel = ref("deepseek-chat");
const savedAiModel = ref("deepseek-chat");
const aiKey = ref("");
const aiBusy = ref(false);
const aiMsg = ref("");
const aiMsgOk = ref(false);

// ---- 识图 AI（视觉模型）配置：每个用户独立保存，仅用于带图片的题目 ----
const visionConfigured = ref(false);
const visionMasked = ref("");
const visionBaseUrl = ref("");
const visionModel = ref("");
const visionKey = ref("");
const visionBusy = ref(false);
const visionMsg = ref("");
const visionMsgOk = ref(false);

async function loadAi() {
  try {
    const c: any = await api.config();
    aiConfigured.value = !!c.aiConfigured;
    aiMasked.value = c.aiKeyMasked || c.config?.ai?.api_key || "";
    aiModel.value = c.config?.ai?.model || "deepseek-chat";
    savedAiModel.value = aiModel.value;
    const v = c.config?.vision || {};
    visionConfigured.value = !!c.visionConfigured;
    visionBaseUrl.value = c.visionBaseUrl || v.base_url || "";
    visionModel.value = c.visionModel || v.model || "";
    visionMasked.value = c.visionKeyMasked || v.api_key || "";
  } catch (e: any) {
    aiMsg.value = e?.message || "读取 AI 配置失败";
  }
}

async function saveVision() {
  visionMsg.value = "";
  visionMsgOk.value = false;
  const baseUrl = visionBaseUrl.value.trim();
  const model = visionModel.value.trim();
  const key = visionKey.value.trim();
  if (!baseUrl || !model) {
    visionMsg.value = "请填写视觉模型 Base URL 和模型名称";
    return;
  }
  if (!key && !visionConfigured.value) {
    visionMsg.value = "请填写视觉模型 API Key";
    return;
  }
  visionBusy.value = true;
  try {
    visionMsg.value = "保存中…";
    const r = await api.aiVisionSave(baseUrl, model, key);
    if (r.ok) {
      visionKey.value = "";
      visionMsg.value = "识图 AI 配置已保存（API Key 已加密，只对你自己的任务生效）";
      visionMsgOk.value = true;
      await loadAi();
    } else {
      visionMsg.value = r.error || "保存失败";
    }
  } catch (e: any) {
    visionMsg.value = e?.message || "保存失败";
  } finally {
    visionBusy.value = false;
  }
}

async function clearVision() {
  if (!confirm("清除识图 AI 配置？清除后带图片的题目会被跳过，不再用视觉模型作答。")) return;
  visionBusy.value = true;
  visionMsg.value = "";
  visionMsgOk.value = false;
  try {
    await api.aiVisionClear();
    visionKey.value = "";
    visionMsg.value = "识图 AI 配置已清除";
    visionMsgOk.value = true;
    await loadAi();
  } catch (e: any) {
    visionMsg.value = e?.message || "清除失败";
  } finally {
    visionBusy.value = false;
  }
}

async function saveAi() {
  aiMsg.value = "";
  aiMsgOk.value = false;
  const key = aiKey.value.trim();
  if (!key && !aiConfigured.value) {
    aiMsg.value = "请填写 DeepSeek API Key";
    return;
  }
  aiBusy.value = true;
  try {
    if (!key) {
      // Key 留空：保留原 Key，只修改模型（如果模型也变了）
      if (aiModel.value === savedAiModel.value) {
        aiMsg.value = "API Key 未修改，模型也没有变化";
        return;
      }
      const r = await api.aiSaveModel(aiModel.value);
      if (r.ok) {
        savedAiModel.value = aiModel.value;
        aiMsg.value = "模型已更新（原 API Key 保持不变）";
        aiMsgOk.value = true;
      } else {
        aiMsg.value = r.error || "保存失败";
      }
      return;
    }
    aiMsg.value = "校验中…";
    const r = await api.aiCheck(key, aiModel.value);
    if (r.ok) {
      aiKey.value = "";
      aiMsg.value = "校验通过，API Key 已加密保存";
      aiMsgOk.value = true;
      await loadAi();
    } else {
      aiMsg.value = r.error || "校验失败";
    }
  } catch (e: any) {
    aiMsg.value = e?.message || "保存失败";
  } finally {
    aiBusy.value = false;
  }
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

onMounted(async () => { await load(); await loadAi(); });
</script>

<template>
  <section class="adv">
    <h2>AI 答题配置</h2>
    <div class="card ai-card">
      <div class="ai-head">
        <h3>DeepSeek API Key</h3>
        <span class="pill" :class="aiConfigured ? 'on' : 'off'">{{ aiConfigured ? "已配置" : "未配置" }}</span>
      </div>
      <p class="help ai-desc">
        章节测验和作业需要 AI 作答。在这里填写并校验你自己的 DeepSeek API Key；保存后加密存储在数据库，可以随时回来修改。
      </p>
      <div class="ai-grid">
        <label class="ai-field">
          <span>模型</span>
          <select v-model="aiModel">
            <option value="deepseek-chat">DeepSeek Flash（快，便宜）</option>
            <option value="deepseek-reasoner">DeepSeek V4-Pro（强，慢一些）</option>
          </select>
        </label>
        <label class="ai-field grow">
          <span>API Key</span>
          <input v-model="aiKey" type="password" autocomplete="off"
                 :placeholder="aiConfigured ? `当前已配置：${aiMasked}，留空则保持不变` : 'sk-...'" />
        </label>
      </div>
      <div class="ai-foot">
        <span class="ai-msg" :class="{ ok: aiMsgOk }">{{ aiMsg }}</span>
        <button class="primary" :disabled="aiBusy" @click="saveAi">
          {{ aiBusy ? "校验中…" : (aiConfigured ? "保存修改" : "校验并保存") }}
        </button>
      </div>
      <p class="help">只修改模型时 API Key 留空，直接点保存即可。</p>
    </div>

    <div class="card ai-card vision-card">
      <div class="ai-head">
        <h3>识图 AI（视觉模型）</h3>
        <span class="pill" :class="visionConfigured ? 'on' : 'off'">{{ visionConfigured ? "已配置" : "未配置" }}</span>
      </div>
      <p class="help ai-desc">
        带图片的题目（例如「[图片] 图中的是什么植物?」、图表、结构式）不能交给纯文本 DeepSeek，需要单独配置一个支持图片输入的多模态视觉模型（OpenAI 兼容 /chat/completions 接口）。
        配置后会连同本题截图交给视觉模型识别；不配置时图片题会跳过，不会瞎猜。
      </p>
      <div class="ai-grid">
        <label class="ai-field grow">
          <span>接口 Base URL</span>
          <input v-model="visionBaseUrl" type="url" autocomplete="off"
                 placeholder="https://dashscope.aliyuncs.com/compatible-mode/v1" />
        </label>
        <label class="ai-field">
          <span>视觉模型名称</span>
          <input v-model="visionModel" autocomplete="off" placeholder="例如 qwen-vl-max / gpt-4o-mini" />
        </label>
        <label class="ai-field grow">
          <span>API Key</span>
          <input v-model="visionKey" type="password" autocomplete="off"
                 :placeholder="visionConfigured ? `当前已配置：${visionMasked}，留空则保持不变` : '视觉模型服务商的 API Key'" />
        </label>
      </div>
      <div class="ai-foot">
        <span class="ai-msg" :class="{ ok: visionMsgOk }">{{ visionMsg }}</span>
        <span class="ai-actions">
          <button v-if="visionConfigured" :disabled="visionBusy" @click="clearVision">清除识图配置</button>
          <button class="primary" :disabled="visionBusy" @click="saveVision">
            {{ visionBusy ? "保存中…" : "保存识图 AI 配置" }}
          </button>
        </span>
      </div>
      <p class="help">
        模型必须支持图片输入（DeepSeek 文本模型不支持）；Base URL 只允许公网 http(s) 地址，私有/本机地址需要服务端管理员配置白名单。
        API Key 会加密保存在你的账号配置中，只影响你自己的任务；只修改地址或模型时 Key 可留空。
      </p>
    </div>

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

/* ------------------------------------------------------------ AI 答题配置 ---- */
.ai-head { display: flex; align-items: center; gap: 8px; margin-bottom: 8px; }
.ai-head h3 { margin: 0; }
.pill.on { color: #6fe3a1; background: rgba(70, 192, 122, .12); border: 1px solid rgba(70, 192, 122, .28); }
.ai-desc { margin: 0 0 12px; line-height: 1.65; }
.ai-grid { display: flex; gap: 12px; align-items: flex-end; flex-wrap: wrap; }
.ai-field { display: flex; flex-direction: column; gap: 6px; font-size: 12px; color: var(--muted); min-width: 180px; }
.ai-field.grow { flex: 1 1 280px; }
.ai-field select, .ai-field input { width: 100%; }
.ai-foot { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin: 12px 0 8px; flex-wrap: wrap; }
.ai-actions { display: inline-flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.ai-msg { font-size: 12px; color: #ffb4bd; }
.ai-msg.ok { color: #7fd18b; }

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
