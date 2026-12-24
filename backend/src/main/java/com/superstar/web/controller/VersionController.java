package com.superstar.web.controller;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/** 运行时版本信息：Web/后端版本统一来自构建版本 0.1.5；Python Core 版本仍以 Kanade 核心版本为准。 */
@RestController
@RequestMapping("/api")
public class VersionController {
    @Value("${superstar.app-version:0.1.5}")
    private String appVersion;

    @GetMapping("/version")
    public Map<String, Object> version() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", "SuperStarWebService / AutoXueXiTongWeb");
        m.put("version", appVersion);
        m.put("webVersion", appVersion);
        m.put("pythonCoreSeries", "Kanade-2.11");
        return m;
    }
}
