package com.superstar.web.controller;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/** 运行时版本信息：需登录后访问；只返回最小必要的 Web 版本号，不暴露内部组件/依赖信息。 */
@RestController
@RequestMapping("/api")
public class VersionController {
    @Value("${superstar.app-version:0.1.5}")
    private String appVersion;

    @GetMapping("/version")
    public Map<String, Object> version() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("version", appVersion);
        m.put("webVersion", appVersion);
        return m;
    }
}
