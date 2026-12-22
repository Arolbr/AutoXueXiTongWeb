import pathlib

ROOTS = [pathlib.Path(r"R:\SuperStar\superstar"), pathlib.Path(r"R:\SuperStarWebService\python-core\superstar")]

for root in ROOTS:
    # ---------------- browser.py ----------------
    p = root / "browser.py"
    s = p.read_text(encoding="utf-8")

    old = '''if "doHomeWorkNew" in u or ("work/task" in u and "workId=" in u):'''
    new = '''if ("doHomeWorkNew" in u or ("work/task" in u and "workId=" in u)
                        or ("api/work" in u and "workId=" in u)):'''
    if old in s and 'api/work' not in s.split("def chapter_quiz_url")[1][:800]:
        s = s.replace(old, new, 1)
        print(f"{root.parent.name}/browser.py: chapter_quiz_url 支持 api/work")

    # open_work_card：兼容新版 iframe[jobid="work-..."]
    old2 = '''          document.querySelectorAll('iframe').forEach(f=>{
            const d=(f.getAttribute('data')||'').replace(/&amp;/g,'&');
            if(d.indexOf(wid)>=0){'''
    new2 = '''          document.querySelectorAll('iframe').forEach(f=>{
            const d=((f.getAttribute('data')||'')+' '+(f.getAttribute('jobid')||'')+' '+(f.getAttribute('src')||'')).replace(/&amp;/g,'&');
            if(d.indexOf(wid)>=0){'''
    if old2 in s:
        s = s.replace(old2, new2, 1)
        print(f"{root.parent.name}/browser.py: open_work_card 兼容 jobid/src")
    p.write_text(s, encoding="utf-8")

    # ---------------- quiz.py ----------------
    p = root / "quiz.py"
    s = p.read_text(encoding="utf-8")
    old3 = '''        ctx = player.find_frame_ctx("doHomeWorkNew", timeout=15)
        if not ctx:
            # 有的章节页默认停在别的任务点上，测验 iframe 不会自动加载：
            # 点一下测验卡片再找一次（找不到就算了，下面还有整页兜底）
            if player.open_work_card(work_id):
                _t.sleep(6)
                ctx = player.find_frame_ctx("doHomeWorkNew", timeout=25)
        raw = player.eval_in_ctx(ctx, JS_WORK_PICK, 25) if ctx else ""'''
    new3 = '''        # 章节测验 iframe 有两代地址：
        #   旧：.../work/doHomeWorkNew?workId=...
        #   新：/mooc-ans/api/work?api=1&workId=<hash>&jobid=work-<hash>&needRedirect=true
        # 新版题目在 api/work 这层 iframe（或其子 iframe）里，只认 doHomeWorkNew 会永远 0 道题。
        def _find_quiz_ctx():
            for kw in ("doHomeWorkNew", "api/work", "workId=", "work/task"):
                c = player.find_frame_ctx(kw, timeout=12 if kw == "doHomeWorkNew" else 6)
                if c:
                    log.info("  → 找到测验 iframe：%s", kw)
                    return c
            return None

        ctx = _find_quiz_ctx()
        if not ctx:
            # 有的章节页默认停在别的任务点上，测验 iframe 不会自动加载：
            # 点一下测验卡片再找一次（找不到就算了，下面还有整页兜底）
            if player.open_work_card(work_id):
                _t.sleep(6)
                ctx = _find_quiz_ctx()
        raw = player.eval_in_ctx(ctx, JS_WORK_PICK, 25) if ctx else ""'''
    if old3 in s:
        s = s.replace(old3, new3, 1)
        print(f"{root.parent.name}/quiz.py: 章节测验 iframe 识别加入 api/work")
    p.write_text(s, encoding="utf-8")
print("done")
