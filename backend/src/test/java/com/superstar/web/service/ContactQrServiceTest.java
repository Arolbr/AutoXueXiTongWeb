package com.superstar.web.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 联系二维码上传类型校验：只接受真实图片魔数，拒绝 SVG/HTML 等可携带脚本的格式。 */
class ContactQrServiceTest {
    @Test
    void detectsOnlyRasterImageMagic() {
        assertEquals("image/png", ContactQrService.detectMime(new byte[]{(byte)0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 0, 0, 0, 0}));
        assertEquals("image/jpeg", ContactQrService.detectMime(new byte[]{(byte)0xff, (byte)0xd8, (byte)0xff, (byte)0xe0, 0, 0, 0, 0, 0, 0, 0, 0}));
        assertEquals("image/gif", ContactQrService.detectMime("GIF89a______".getBytes()));
        assertEquals("image/webp", ContactQrService.detectMime(new byte[]{'R','I','F','F',0,0,0,0,'W','E','B','P'}));
        assertEquals("", ContactQrService.detectMime("<svg xmlns='http://www.w3.org/2000/svg'></svg>".getBytes()));
        assertEquals("", ContactQrService.detectMime("<html><script>alert(1)</script></html>".getBytes()));
        assertEquals("", ContactQrService.detectMime(new byte[0]));
    }
}
