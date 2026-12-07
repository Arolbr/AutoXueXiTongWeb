import pathlib

FE = pathlib.Path(r"R:\SuperStarWebService\frontend")

# ---------------- api.ts ----------------
p = FE / "src" / "api.ts"
s = p.read_text(encoding="utf-8")
if "faceUpload" not in s:
    s = s.replace("export const api = {",
'''async function uploadFile(url: string, file: File): Promise<any> {
  const fd = new FormData();
  fd.append("file", file);
  const r = await fetch(url, {
    method: "POST",
    headers: { "X-Token": token(), "X-Device": deviceId() },
    body: fd
  });
  const text = await r.text();
  let j: any = {};
  try { j = JSON.parse(text); } catch { j = { error: text }; }
  if (!r.ok) throw new Error(j.message || j.error || `上传失败(${r.status})`);
  return j;
}

export const api = {
  faceStatus: () => req<{ configured: boolean; path: string }>("/api/face/status"),
  faceUpload: (file: File) => uploadFile("/api/face/upload", file),
  faceClear: () => req<any>("/api/face", { method: "DELETE" }),''', 1)
    p.write_text(s, encoding="utf-8")
    print("api.ts face 接口")

# ---------------- Advanced.vue 加卡片 ----------------
p = FE / "src" / "views" / "Advanced.vue"
s = p.read_text(encoding="utf-8")
if "faceStatus" not in s:
    s = s.replace('import { api } from "../api";', 'import { api } from "../api";', 1)
    s = s.replace("const busy = ref(false);",
'''const busy = ref(false);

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
}''', 1)

    s = s.replace("onMounted(load);", "onMounted(async () => { await load(); await loadFace(); });", 1)

    s = s.replace('''    <h2>高级设置</h2>''',
'''    <h2>人脸核验（自动通过）</h2>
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

    <h2>高级设置</h2>''', 1)

    # 样式
    s = s.replace('''.q { width: 64px; }''',
'''.q { width: 64px; }
.facrow { display: flex; gap: 10px; align-items: center; flex-wrap: wrap; }
.upload { position: relative; overflow: hidden; display: inline-block; padding: 8px 14px;
          border: 1px dashed #33415a; border-radius: 10px; cursor: pointer; font-size: 13px; }
.upload input { position: absolute; inset: 0; opacity: 0; cursor: pointer; }
.pill { font-size: 12px; padding: 3px 10px; border-radius: 999px; }
.pill.on { background: rgba(70,192,122,.15); color: #6ddc9a; border: 1px solid rgba(70,192,122,.35); }
.pill.off { background: rgba(232,163,61,.13); color: #e8a33d; border: 1px solid rgba(232,163,61,.3); }
.danger { border-color: #7a2c2c; color: #ff9a9a; font-size: 12px; }''', 1)

    p.write_text(s, encoding="utf-8")
    print("Advanced.vue 人脸卡片")
