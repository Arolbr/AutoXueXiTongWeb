package com.superstar.web.controller;

import com.superstar.web.entity.AppUser;
import com.superstar.web.service.ContactQrService;
import com.superstar.web.ws.UserSocket;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.Map;

/** 群二维码 / 联系方式二维码：管理员在「系统设置」上传/删除，登录用户只读展示。 */
@RestController
@RequestMapping("/api")
public class ContactQrController {
    private final ContactQrService service;
    private final UserSocket userSocket;

    public ContactQrController(ContactQrService service, UserSocket userSocket) {
        this.service = service;
        this.userSocket = userSocket;
    }

    private AppUser user(HttpServletRequest req) {
        AppUser u = (AppUser) req.getAttribute("appUser");
        if (u == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未登录");
        return u;
    }

    private AppUser admin(HttpServletRequest req) {
        AppUser u = user(req);
        if (u.getIsAdmin() == null || u.getIsAdmin() != 1 || !"admin".equals(req.getAttribute("authType"))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "需要管理员权限");
        }
        return u;
    }

    /** 登录用户读取当前联系方式二维码（未设置时 enabled=false）。 */
    @GetMapping("/contact/qr")
    public Map<String, Object> userQr(HttpServletRequest req) {
        user(req);
        return service.publicInfo();
    }

    @GetMapping("/admin/contact-qr")
    public Map<String, Object> adminQr(HttpServletRequest req) {
        admin(req);
        return service.publicInfo();
    }

    @PostMapping(value = "/admin/contact-qr", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String, Object> upload(@RequestParam("file") MultipartFile file, HttpServletRequest req) throws Exception {
        AppUser a = admin(req);
        if (file == null || file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择要上传的二维码图片");
        }
        if (file.getSize() > ContactQrService.MAX_BYTES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "二维码图片不能超过 3MB");
        }
        service.save(file.getBytes(), file.getOriginalFilename(), a.getId());
        try { userSocket.broadcastAll("contact_qr"); } catch (Exception ignored) {}
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.putAll(service.publicInfo());
        return out;
    }

    @DeleteMapping("/admin/contact-qr")
    public Map<String, Object> clear(HttpServletRequest req) {
        admin(req);
        service.clear();
        try { userSocket.broadcastAll("contact_qr"); } catch (Exception ignored) {}
        return Map.of("ok", true, "enabled", false);
    }
}
