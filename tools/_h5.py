import pathlib

p = pathlib.Path(r"R:\SuperStar\tools\face_h5_test.py")
s = p.read_text(encoding="utf-8")

old = '''        url = ("https://mooc1.chaoxing.com/mycourse/studentstudy"
               f"?chapterId={chapter}&courseId={course}&clazzid={clazz}&enc=")'''

new = '''        # 用 API 拿到带 enc 的正确 URL
        from superstar.api import ChaoxingAPI, Chapter, Course
        from superstar.http import ChaoxingSession

        cfg2 = Config()
        cfg2.account.username = account
        sess = ChaoxingSession(cfg2)
        sess.s.cookies.update({k: v for k, v in cookies.items() if isinstance(v, str)})
        api2 = ChaoxingAPI(sess, cfg2)
        co = Course(course_id=course, clazz_id=clazz, title="probe")
        ch = Chapter(knowledge_id=chapter, title="probe")
        try:
            for c in api2.list_chapters(co):
                if c.knowledge_id == chapter:
                    ch = c
                    break
        except Exception as exc:  # noqa: BLE001
            print("章节解析失败:", exc)
        url = api2.study_url(co, ch)
        print("URL:", url[:180])'''

if old in s:
    s = s.replace(old, new, 1)
    p.write_text(s, encoding="utf-8")
    print("已改用 api.study_url")
else:
    print("锚点未命中")
