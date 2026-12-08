import pathlib

p = pathlib.Path(r"R:\SuperStar\superstar\parallel.py")
s = p.read_text(encoding="utf-8")

# 把 _scanner 改成多线程扫描（3 路），大幅缩短"视频迟迟不被拉起"的等待
start = s.index("    def _scanner(self, course: Course, pending: list[Chapter], rep: Any, deadline: float | None) -> None:")
end = s.index("        finally:", start)

new = '''    def _scanner(self, course: Course, pending: list[Chapter], rep: Any,
                 deadline: float | None) -> None:
        """独立扫描线程：多路并发把所有章节的任务点铺进各自队列。

        原来串行扫描，96 章要 3~4 分钟，视频泳道要等到扫到第一个视频才启动。
        现在 3 路并发，并且按"先视频、后文档/测验"的顺序入队。
        """
        import concurrent.futures as _cf

        def scan_one(ch: Chapter) -> None:
            if self.stop.is_set():
                return
            if deadline and time.time() > deadline:
                with self.lock:
                    rep.failed.append(f"时间上限中断于《{ch.title}》")
                self.stop.set()
                return
            try:
                jobs = self.api.get_jobs(course, ch)
            except CaptchaBlocked as exc:
                self._block(f"任务点扫描触发风控: {exc}")
                return
            except Exception as exc:  # noqa: BLE001
                with self.lock:
                    rep.failed.append(f"{ch.title}: 任务点拉取失败 {exc}")
                log.warning("章节《%s》任务点拉取失败: %s", ch.title[:20], exc)
                return

            # 视频优先入队：让视频泳道尽早开工
            if self.cfg.task.do_video and ((not self.only) or "video" in self.only):
                for job in jobs:
                    if job.kind != "video":
                        continue
                    if self.cfg.task.skip_finished and job.finished:
                        self._record(ch, TaskStat(kind="video", title=job.title, ok=True,
                                                  skipped=True, note="已完成，跳过"))
                        continue
                    self.q_video.put((course, ch, job))

            doc_ok = (not self.only) or bool(self.only & {"document", "audio", "doc"})
            if doc_ok and (self.cfg.task.do_document or self.cfg.task.do_audio):
                for job in jobs:
                    if job.kind == "document" and self.cfg.task.do_document:
                        self.q_doc.put((course, ch, job))
                    elif job.kind == "audio" and self.cfg.task.do_audio:
                        self.q_doc.put((course, ch, job))
                    elif job.kind == "book":
                        self.q_doc.put((course, ch, job))

            if self.cfg.task.do_quiz and ((not self.only) or "quiz" in self.only):
                quiz_jobs = [j for j in jobs if j.kind == "quiz"]
                if quiz_jobs:
                    self.q_quiz.put((course, ch, quiz_jobs))

            if self.cfg.task.do_homework and (not self.only or "homework" in self.only):
                pass   # 作业走独立扫描

            scanned = getattr(self, "_scanned", 0) + 1
            self._scanned = scanned
            if scanned % 10 == 0:
                log.info("扫描进度 %d/%d 章", scanned, len(pending))

        try:
            with _cf.ThreadPoolExecutor(max_workers=3) as pool:
                list(pool.map(scan_one, pending))
'''

s = s[:start] + new + s[end:]
p.write_text(s, encoding="utf-8")
print("parallel._scanner 改为 3 路并发 + 视频优先")
