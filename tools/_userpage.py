import pathlib

p = pathlib.Path(r"R:\SuperStarWebService\frontend\src\views\Admin.vue")
s = p.read_text(encoding="utf-8")

# 1) 状态
if "userKeyword" not in s:
    s = s.replace("const page = ref(1);",
"""const page = ref(1);

// ---- 用户列表：搜索 + 分页 ----
const userKeyword = ref("");
const userPage = ref(1);
const USER_PAGE = 10;

const filteredUsers = computed(() => {
  const k = userKeyword.value.trim().toLowerCase();
  if (!k) return users.value;
  return users.value.filter((u: any) =>
    String(u.name || "").toLowerCase().includes(k) ||
    String(u.account || "").toLowerCase().includes(k) ||
    String(u.aiModel || "").toLowerCase().includes(k) ||
    String(u.banFlags || "").toLowerCase().includes(k)
  );
});
const userPageCount = computed(() => Math.max(1, Math.ceil(filteredUsers.value.length / USER_PAGE)));
const pagedUsers = computed(() =>
  filteredUsers.value.slice((userPage.value - 1) * USER_PAGE, userPage.value * USER_PAGE));

function resetUserPage() { userPage.value = 1; }""", 1)

# 2) 搜索框 + 分页条
if "userKeyword" in s and 'v-model="userKeyword"' not in s:
    s = s.replace("    <h2>用户管理</h2>",
'''    <h2>用户管理</h2>
    <div class="row-form">
      <input v-model="userKeyword" class="search" placeholder="搜索姓名 / 账号 / 模型 / 封禁板块"
             @input="resetUserPage" />
      <button v-if="userKeyword" @click="userKeyword = ''; resetUserPage()">清除</button>
      <span class="hint">共 {{ filteredUsers.length }} 人</span>
    </div>''', 1)

    s = s.replace('<tr v-for="u in users" :key="u.id">', '<tr v-for="u in pagedUsers" :key="u.id">', 1)
    s = s.replace('<tr v-if="!pagedTasks.length">', '<tr v-if="!pagedTasks.length">', 1)

    # 用户表结束（L353 的那个 </table>）后加分页条
    idx = s.find("</table>")
    if idx > 0:
        pager = '''
    <div class="pager" v-if="userPageCount > 1">
      <button :disabled="userPage <= 1" @click="userPage = 1">«</button>
      <button :disabled="userPage <= 1" @click="userPage--">上一页</button>
      <span class="pn">{{ userPage }} / {{ userPageCount }}</span>
      <button :disabled="userPage >= userPageCount" @click="userPage++">下一页</button>
      <button :disabled="userPage >= userPageCount" @click="userPage = userPageCount">»</button>
    </div>
'''
        s = s[: idx + len("</table>")] + pager + s[idx + len("</table>") :]

    # 样式
    s = s.replace(".q { width: 64px; }", ".q { width: 64px; }\n.search { flex: 1 1 240px; min-width: 0; }", 1)

p.write_text(s, encoding="utf-8")
print("用户列表：搜索 + 分页")
