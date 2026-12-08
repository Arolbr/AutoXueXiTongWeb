import pathlib

p = pathlib.Path(r"R:\SuperStar\tools\face_probe.py")
s = p.read_text(encoding="utf-8")

if "[7] marg" not in s:
    anchor = '''    print(f"[6] 章节页: {r3.status_code} 长度={len(page)} 命中标记={hit or '无（可能已解除）'}")'''
    add = anchor + '''

    # [7] 读这节课的任务点快照（marg），看是否还带人脸标记
    try:
        from superstar.api import Chapter as _Ch
        from superstar.api import ChaoxingAPI as _API
        from superstar.api import Course as _Co
        from superstar.config import Config as _Cfg
        from superstar.http import ChaoxingSession as _Sess

        cfg = _Cfg()
        cfg.account.username = account
        sess = _Sess(cfg)
        sess.s.cookies.update({k: v for k, v in cookies.items() if isinstance(v, str)})
        api = _API(sess, cfg)
        co = _Co(course_id=ids["courseId"], clazz_id=ids["clazzId"],
                 title="probe", cpi=ids["cpi"])
        ch = _Ch(knowledge_id=ids["chapterId"], title="probe")
        marg = api.load_marg(co, ch) or {}
        txt = json.dumps(marg, ensure_ascii=False)
        flags = [w for w in ("faceCheck", "facecheck", "isFace", "人脸") if w in txt]
        print(f"[7] marg: 键={list(marg)[:8]} 长度={len(txt)} 人脸字样={flags or '无'}")
    except Exception as exc:  # noqa: BLE001
        print("[7] marg 失败:", exc)'''
    s = s.replace(anchor, add, 1)
    p.write_text(s, encoding="utf-8")
    print("已加 marg 检查")
else:
    print("已有 marg 检查")
