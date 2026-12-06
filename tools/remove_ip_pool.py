"""移除 IP 池功能（风控改为"用户自己等 + 降低请求频率"）。

运行：R:\\python\\python.exe -X utf8 R:\\SuperStarWebService\\tools\\remove_ip_pool.py
"""
from pathlib import Path

ROOT = Path(r"R:\SuperStarWebService")
BE = ROOT / "backend" / "src" / "main" / "java" / "com" / "superstar" / "web"
FE = ROOT / "frontend"


def delete_files() -> None:
    for rel in ("service/IpPoolService.java", "entity/IpNode.java", "mapper/IpNodeMapper.java"):
        p = BE / rel
        if p.exists():
            p.unlink()
            print("删除", rel)


def rewrite_admin() -> None:
    p = BE / "controller" / "AdminController.java"
    s = p.read_text(encoding="utf-8")
    # 去掉 ipPool 依赖与 /ips 端点
    s = s.replace("import com.superstar.web.service.IpPoolService;\n", "")
    s = s.replace("    private final IpPoolService ipPool;\n", "")
    s = s.replace("IpPoolService ipPool, ", "")
    s = s.replace("        this.ipPool = ipPool;\n", "")
    # 删除 ips 相关方法块（三个）
    import re
    for pattern in (
        r"\n    @GetMapping\(\"/ips\"\).*?\n    }\n",
        r"\n    @PostMapping\(\"/ips\"\).*?\n    }\n",
        r"\n    @DeleteMapping\(\"/ips/\{id\}\"\).*?\n    }\n",
    ):
        s = re.sub(pattern, "\n", s, flags=re.S)
    p.write_text(s, encoding="utf-8")
    print("patch AdminController")


def patch_task_service() -> None:
    p = BE / "service" / "TaskService.java"
    s = p.read_text(encoding="utf-8")
    import re
    s = s.replace("    private final IpPoolService ipPool;\n", "")
    s = s.replace("IpPoolService ipPool, ", "")
    s = s.replace("        this.ipPool = ipPool;\n", "")

    # 去掉租约与 proxy 注入
    s = re.sub(r"\n\s*IpNode node = ipPool\.lease\(taskId\);\n\s*String proxy = node == null \? \"\" : node\.getEndpoint\(\);\n\s*task\.setProxy\(proxy\);", "", s)
    # 去掉结束记账
    s = re.sub(r"\n\s*long spent = task\.getCreatedAt\(\).*?ipPool\.recordFinish\(taskId, captcha, \"FAILED\"\.equals\(task\.getStatus\(\)\), spent\);", "", s, flags=re.S)
    s = s.replace("            ipPool.release(taskId, captcha);\n", "")
    # 去掉验证码标记
    s = re.sub(r"\n\s*captcha = true;\n\s*ipPool\.markCaptcha\(taskId\);.*?\n\s*\}", "\n                    captcha = true;", s, flags=re.S)
    # 去掉换 IP 重试整块
    s = re.sub(r"\n\s*// 风控失败：池里还有未分配的 IP 就换一个重试.*?}, 15, java\.util\.concurrent\.TimeUnit\.SECONDS\);\n\s*\}", "", s, flags=re.S)
    p.write_text(s, encoding="utf-8")
    print("patch TaskService")


def patch_frontend() -> None:
    p = FE / "src" / "api.ts"
    s = p.read_text(encoding="utf-8")
    s = s.replace('  adminIps: () => req<any[]>("/api/admin/ips"),\n', "")
    s = s.replace('''  adminAddIp: (endpoint: string, provider: string) =>
    req<any>("/api/admin/ips", { method: "POST", body: JSON.stringify({ endpoint, provider }) }),
  adminDelIp: (id: number) => req<any>(`/api/admin/ips/${id}`, { method: "DELETE" }),
''', "")
    s = s.replace('''  ips: () => req<any[]>("/api/ips"),
''', "")
    p.write_text(s, encoding="utf-8")
    print("patch api.ts")

    p = FE / "src" / "views" / "Admin.vue"
    s = p.read_text(encoding="utf-8")
    s = s.replace("const ips = ref<any[]>([]);\n", "")
    s = s.replace("    ips.value = await api.adminIps();\n", "")
    import re
    s = re.sub(r"\n    <h2>IP 池（管理员统一维护）</h2>.*?\n    </table>\n", "\n", s, flags=re.S)
    # 代理列也去掉
    s = s.replace('<th>代理</th>', '')
    s = s.replace("<td data-label=\"代理\" class=\"mono\">{{ t.proxy || \"-\" }}</td>\n          ", "")
    s = s.replace('          <td class="mono">{{ t.proxy || "-" }}</td>\n', "")
    p.write_text(s, encoding="utf-8")
    print("patch Admin.vue")


def main() -> None:
    delete_files()
    rewrite_admin()
    patch_task_service()
    patch_frontend()


if __name__ == "__main__":
    main()
