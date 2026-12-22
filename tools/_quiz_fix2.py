import pathlib

ROOTS = [pathlib.Path(r"R:\SuperStar\superstar"), pathlib.Path(r"R:\SuperStarWebService\python-core\superstar")]

for root in ROOTS:
    p = root / "quiz.py"
    s = p.read_text(encoding="utf-8")

    # ---------- 1) 新增：带重试的题目提取 ----------
    helper = '''
def _extract_items_retry(player: Any, JS_WORK_PICK: str, deadline: float = 45.0) -> dict[str, Any]:
    """章节页里找测验 iframe 并提取题目，带重试。

    并行跑课时 Chrome 的后台标签页会被降频，测验 iframe（新版是嵌套的
    /mooc-ans/api/work）可能十几秒后才把题目渲染出来；只找一次就会 0 道题。
    这里在 deadline 内轮流尝试所有候选 frame，谁先出题就用谁。
    """
    import time as _t

    kws = ("doHomeWorkNew", "api/work", "workId=", "work/task")
    t0 = _t.time()
    best: dict[str, Any] = {"items": [], "dropped": 0}
    while _t.time() - t0 < deadline:
        for kw in kws:
            try:
                ctx = player.find_frame_ctx(kw, timeout=3)
            except Exception:  # noqa: BLE001
                ctx = None
            if not ctx:
                continue
            try:
                raw = player.eval_in_ctx(ctx, JS_WORK_PICK, 20)
            except Exception:  # noqa: BLE001
                continue
            data = _as_items(raw)
            if len(data.get("items") or []) > len(best.get("items") or []):
                best = data
                if best.get("items"):
                    return best
        _t.sleep(2)
    return best


'''
    if "_extract_items_retry" not in s:
        s = s.replace("def run_quiz_browser(", helper.lstrip("\n") + "def run_quiz_browser(", 1)

    # ---------- 2) 章节页分支：使用重试提取 ----------
    old = '''        ctx = _find_quiz_ctx()
        if not ctx:
            # 有的章节页默认停在别的任务点上，测验 iframe 不会自动加载：
            # 点一下测验卡片再找一次（找不到就算了，下面还有整页兜底）
            if player.open_work_card(work_id):
                _t.sleep(6)
                ctx = _find_quiz_ctx()
        raw = player.eval_in_ctx(ctx, JS_WORK_PICK, 25) if ctx else ""
        data = _as_items(raw)
        if not (data.get("items") or []):
            try:
                data = player.extract_work(api.study_url(course, chapter))
            except Exception as exc:  # noqa: BLE001
                log.debug("回退提取失败: %s", exc)'''
    new = '''        ctx = _find_quiz_ctx()
        data = _as_items(player.eval_in_ctx(ctx, JS_WORK_PICK, 25) if ctx else "")
        if not (data.get("items") or []):
            # 后台标签页被降频时题目会晚到：等最多 30 秒反复取
            log.info("  → 暂未取到题目，等待测验 iframe 渲染（最多 30 秒）…")
            data = _extract_items_retry(player, JS_WORK_PICK, deadline=30)
        if not (data.get("items") or []):
            # 有的章节页默认停在别的任务点上，测验 iframe 不会自动加载：
            # 点一下测验卡片再找一次
            if player.open_work_card(work_id):
                _t.sleep(6)
                data = _extract_items_retry(player, JS_WORK_PICK, deadline=25)
        if not (data.get("items") or []):
            try:
                data = player.extract_work(api.study_url(course, chapter))
            except Exception as exc:  # noqa: BLE001
                log.debug("回退提取失败: %s", exc)'''
    if old in s:
        s = s.replace(old, new, 1)
        print(f"{root.parent.name}/quiz.py: 章节页分支加重试")
    else:
        print(f"!! {root.parent.name}/quiz.py 章节页分支锚点未命中")

    # ---------- 3) quiz_url 分支：也加重试 ----------
    old2 = '''        data = _as_items(player._eval(JS_WORK_PICK, 25))
        log.info("  → 抓到题目 %d 个", len(data.get("items") or []))
        if not (data.get("items") or []):
            try:
                data = player.extract_work(quiz_url)'''
    new2 = '''        data = _as_items(player._eval(JS_WORK_PICK, 25))
        log.info("  → 抓到题目 %d 个", len(data.get("items") or []))
        if not (data.get("items") or []):
            # 页面/字体还在渲染：再等等，直接在文档和各级 iframe 里重试
            _dl = _t.time() + 25
            while _t.time() < _dl and not (data.get("items") or []):
                _t.sleep(3)
                data = _as_items(player._eval(JS_WORK_PICK, 25))
        if not (data.get("items") or []):
            try:
                data = player.extract_work(quiz_url)'''
    if old2 in s:
        s = s.replace(old2, new2, 1)
        print(f"{root.parent.name}/quiz.py: quiz_url 分支加重试")
    else:
        print(f"!! {root.parent.name}/quiz.py quiz_url 分支锚点未命中")

    p.write_text(s, encoding="utf-8")
print("done")
