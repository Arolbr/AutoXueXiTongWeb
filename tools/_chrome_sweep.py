import pathlib

TS = pathlib.Path(r"R:\SuperStarWebService\backend\src\main\java\com\superstar\web\service\TaskService.java")
AC = pathlib.Path(r"R:\SuperStarWebService\backend\src\main\java\com\superstar\web\controller\AdminController.java")

# ---------------- 1) TaskService：僵尸 Chrome 定期清扫 ----------------
s = TS.read_text(encoding="utf-8")
if "sweepOrphanChrome" not in s:
    s = s.replace("    /** 杀掉命令行里带某段 profile 标识的 chrome",
'''    /**
     * 清扫僵尸 Chrome：命令行里带 chrome-profile-<taskId>- 的进程，
     * 如果那个任务已经不在 running 里，就直接杀掉。
     * 每 3 分钟跑一次，任务结束也会调用一次。
     */
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 180_000)
    public void sweepOrphanChrome() {
        try {
            String ps = "Get-CimInstance Win32_Process -Filter \\"Name='chrome.exe'\\" "
                    + "| Where-Object { $_.CommandLine -like '*chrome-profile*' } "
                    + "| ForEach-Object { \\"$($_.ProcessId)|$($_.CommandLine)\\" }";
            Process p = new ProcessBuilder("powershell", "-NoProfile", "-Command", ps)
                    .redirectErrorStream(true).start();
            try (var r = new BufferedReader(new java.io.InputStreamReader(
                    p.getInputStream(), java.nio.charset.StandardCharsets.UTF_8))) {
                String line;
                int killed = 0;
                while ((line = r.readLine()) != null) {
                    int bar = line.indexOf('|');
                    if (bar <= 0) continue;
                    String pidStr = line.substring(0, bar).trim();
                    String cmd = line.substring(bar + 1);
                    java.util.regex.Matcher m = java.util.regex.Pattern
                            .compile("chrome-profile-(\\\\d+)-").matcher(cmd);
                    Long ownerTask = m.find() ? Long.valueOf(m.group(1)) : null;
                    boolean alive = ownerTask != null && running.containsKey(ownerTask);
                    if (!alive) {
                        try {
                            new ProcessBuilder("taskkill", "/PID", pidStr, "/T", "/F")
                                    .redirectErrorStream(true).start().waitFor(10,
                                            java.util.concurrent.TimeUnit.SECONDS);
                            killed++;
                        } catch (Exception ignored) {
                        }
                    }
                }
                if (killed > 0) log.info("清扫僵尸 Chrome：杀掉 {} 个进程", killed);
            }
        } catch (Exception e) {
            log.debug("清扫 Chrome 失败: {}", e.toString());
        }
    }

    /** 杀掉命令行里带某段 profile 标识的 chrome''', 1)
    TS.write_text(s, encoding="utf-8")
    print("TaskService: 僵尸 Chrome 定时清扫")

# ---------------- 2) 管理端加手动清理按钮接口 ----------------
s = AC.read_text(encoding="utf-8")
if "sweep" not in s:
    s = s.replace('    @GetMapping("/settings")',
'''    /** 手动清理僵尸 Chrome。 */
    @PostMapping("/chrome/sweep")
    public Map<String, Object> sweep(HttpServletRequest req) {
        admin(req);
        taskService.sweepOrphanChrome();
        return Map.of("ok", true);
    }

    @GetMapping("/settings")''', 1)
    AC.write_text(s, encoding="utf-8")
    print("AdminController: /chrome/sweep")
