package com.superstar.web.service;

import jakarta.annotation.PostConstruct;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 管理员上传的群二维码/联系方式二维码图片：存数据库，仅管理员可改，登录用户可读取展示。 */
@Service
public class ContactQrService {
    public static final int MAX_BYTES = 3 * 1024 * 1024;
    private final JdbcTemplate jdbc;

    public ContactQrService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @PostConstruct
    public void init() {
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS app_contact_qr (
                  id TINYINT NOT NULL PRIMARY KEY,
                  mime VARCHAR(32) NOT NULL,
                  image LONGBLOB NOT NULL,
                  size INT NOT NULL,
                  updated_at DATETIME NOT NULL,
                  updated_by BIGINT NULL
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4""");
    }

    /** 只信任文件头魔数，不信任客户端 Content-Type/扩展名；拒绝 SVG/HTML 等可携带脚本的格式。 */
    public static String detectMime(byte[] b) {
        if (b == null || b.length < 12) return "";
        if ((b[0] & 0xff) == 0x89 && b[1] == 0x50 && b[2] == 0x4e && b[3] == 0x47
                && b[4] == 0x0d && b[5] == 0x0a && b[6] == 0x1a && b[7] == 0x0a) return "image/png";
        if ((b[0] & 0xff) == 0xff && (b[1] & 0xff) == 0xd8 && (b[2] & 0xff) == 0xff) return "image/jpeg";
        if (b[0] == 'G' && b[1] == 'I' && b[2] == 'F' && b[3] == '8'
                && (b[4] == '7' || b[4] == '9') && b[5] == 'a') return "image/gif";
        if (b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') return "image/webp";
        return "";
    }

    public void save(byte[] bytes, String originalName, long adminId) {
        if (bytes == null || bytes.length == 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择要上传的二维码图片");
        }
        if (bytes.length > MAX_BYTES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "二维码图片不能超过 3MB");
        }
        String mime = detectMime(bytes);
        if (mime.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "仅支持 PNG / JPG / GIF / WEBP 图片（不接受 SVG 等格式）");
        }
        LocalDateTime now = LocalDateTime.now();
        Integer cnt = jdbc.queryForObject("SELECT COUNT(*) FROM app_contact_qr WHERE id=1", Integer.class);
        if (cnt != null && cnt > 0) {
            jdbc.update("UPDATE app_contact_qr SET mime=?,image=?,size=?,updated_at=?,updated_by=? WHERE id=1",
                    mime, bytes, bytes.length, now, adminId);
        } else {
            jdbc.update("INSERT INTO app_contact_qr(id,mime,image,size,updated_at,updated_by) VALUES(1,?,?,?,?,?)",
                    mime, bytes, bytes.length, now, adminId);
        }
    }

    public void clear() {
        jdbc.update("DELETE FROM app_contact_qr WHERE id=1");
    }

    /** 对已登录用户只返回 data URL / 元信息，不暴露管理字段。 */
    public Map<String, Object> publicInfo() {
        List<Map<String, Object>> rows = jdbc.query(
                "SELECT mime,image,size,updated_at FROM app_contact_qr WHERE id=1", (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("mime", rs.getString("mime"));
                    m.put("image", rs.getBytes("image"));
                    m.put("size", rs.getInt("size"));
                    java.sql.Timestamp ts = rs.getTimestamp("updated_at");
                    m.put("updatedAt", ts == null ? null : ts.toLocalDateTime().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
                    return m;
                });
        Map<String, Object> out = new LinkedHashMap<>();
        if (rows.isEmpty()) {
            out.put("enabled", false);
            return out;
        }
        Map<String, Object> r = rows.get(0);
        byte[] img = (byte[]) r.get("image");
        String mime = String.valueOf(r.get("mime"));
        out.put("enabled", true);
        out.put("mime", mime);
        out.put("size", r.get("size"));
        out.put("updatedAt", r.get("updatedAt"));
        out.put("image", "data:" + mime + ";base64," + Base64.getEncoder().encodeToString(img));
        return out;
    }
}
