import pathlib

p = pathlib.Path(r"R:\SuperStarWebService\backend\src\main\java\com\superstar\web\ws\TaskSocket.java")
s = p.read_text(encoding="utf-8")

# 1) 确保注入了 WsTicketService
if "WsTicketService tickets" not in s:
    s = s.replace("import org.springframework.stereotype.Component;",
                  "import com.superstar.web.service.WsTicketService;\nimport org.springframework.stereotype.Component;", 1)
    s = s.replace("    private final TaskMapper taskMapper;",
                  "    private final TaskMapper taskMapper;\n    private final WsTicketService tickets;", 1)
    s = s.replace("public TaskSocket(TaskMapper taskMapper, AppUserMapper userMapper) {",
                  "public TaskSocket(TaskMapper taskMapper, AppUserMapper userMapper, WsTicketService tickets) {", 1)
    s = s.replace("        this.userMapper = userMapper;",
                  "        this.userMapper = userMapper;\n        this.tickets = tickets;", 1)
    print("注入 WsTicketService")

# 2) userOf 里先认 ticket
old = '''            if (token == null || token.isBlank()) return null;'''
new = '''            // 一次性 ticket 优先（前端用 /api/ws/ticket 换取，URL 不暴露长期 token）
            String tk = null;
            if (query != null && !query.isBlank()) {
                for (String kv : query.split("&")) {
                    int i = kv.indexOf('=');
                    if (i > 0 && "ticket".equals(kv.substring(0, i))) {
                        tk = URLDecoder.decode(kv.substring(i + 1), StandardCharsets.UTF_8);
                    }
                }
            }
            WsTicketService.Ticket t = tickets.consume(tk);
            if (t != null) {
                AppUser tu = userMapper.selectById(t.userId());
                if (tu != null && (tu.getBanned() == null || tu.getBanned() != 1)) {
                    return tu;
                }
            }

            if (token == null || token.isBlank()) return null;'''
assert old in s, "anchor missing"
s = s.replace(old, new, 1)
p.write_text(s, encoding="utf-8")
print("userOf 支持 ticket")
