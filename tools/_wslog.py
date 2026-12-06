import pathlib

p = pathlib.Path(r"R:\SuperStarWebService\backend\src\main\java\com\superstar\web\ws\TaskSocket.java")
s = p.read_text(encoding="utf-8")

if "WS-CLOSE" not in s:
    # close() 打印原因
    s = s.replace("    private void close(WebSocketSession session, CloseStatus status) {",
'''    private void close(WebSocketSession session, CloseStatus status) {
        log.warn("WS-CLOSE code={} reason={} uri={}", status.getCode(), status.getReason(),
                session.getUri());''', 1)
    # 连接建立失败时也记录
    s = s.replace('''        if (u == null) {
            close(session, UNAUTHORIZED);''',
'''        if (u == null) {
            log.warn("WS-AUTH 失败：ticket/token 无效 task={}", taskId);
            close(session, UNAUTHORIZED);''', 1)
    s = s.replace('''        if (!allowed(taskId, u)) {
            close(session, FORBIDDEN);''',
'''        if (!allowed(taskId, u)) {
            log.warn("WS-AUTH 无权限 task={} user={} admin={}", taskId, u.getId(), u.getIsAdmin());
            close(session, FORBIDDEN);''', 1)
    p.write_text(s, encoding="utf-8")
    print("TaskSocket 加了关闭日志")
