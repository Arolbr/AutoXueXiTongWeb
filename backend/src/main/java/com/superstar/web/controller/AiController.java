package com.superstar.web.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.superstar.web.entity.AppUser;
import com.superstar.web.service.ConfigService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

/** DeepSeek Key 校验：接口地址固定，只让用户选模型 + 填自己的 key。 */
@RestController
@RequestMapping("/api/ai")
public class AiController {

    private static final String ENDPOINT = "https://api.deepseek.com/chat/completions";
    private final ObjectMapper json = new ObjectMapper();
    private final ConfigService configService;

    public AiController(ConfigService configService) {
        this.configService = configService;
    }

    @PostMapping("/check")
    public JsonNode check(@RequestBody Map<String, String> body, HttpServletRequest req) throws Exception {
        String key = body.getOrDefault("apiKey", "").trim();
        String model = body.getOrDefault("model", "deepseek-chat");
        if (key.isEmpty()) {
            return json.createObjectNode().put("ok", false).put("error", "请填写 API Key");
        }
        var payload = json.createObjectNode();
        payload.put("model", model);
        var messages = payload.putArray("messages");
        var m = messages.addObject();
        m.put("role", "user");
        m.put("content", "ping");
        payload.put("max_tokens", 1);

        try {
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
            HttpRequest request = HttpRequest.newBuilder(URI.create(ENDPOINT))
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + key)
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload)))
                    .build();
            HttpResponse<String> resp = client.send(request, HttpResponse.BodyHandlers.ofString());
            int code = resp.statusCode();
            if (code == 200) {
                AppUser u = (AppUser) req.getAttribute("appUser");
                configService.saveAiKey(u.getCxUsername(), key, model);
                return json.createObjectNode().put("ok", true);
            }
            String err = code == 401 ? "Key 无效（401）" : ("调用失败 HTTP " + code);
            return json.createObjectNode().put("ok", false).put("error", err);
        } catch (Exception e) {
            return json.createObjectNode().put("ok", false).put("error", "网络异常: " + e.getMessage());
        }
    }

    /** 修改模型但保留已加密保存的 Key（Key 留空保存时使用）。 */
    @PostMapping("/model")
    public JsonNode saveModel(@RequestBody Map<String, String> body, HttpServletRequest req) {
        AppUser u = (AppUser) req.getAttribute("appUser");
        String model = body.getOrDefault("model", "deepseek-chat").trim();
        if (!"deepseek-chat".equals(model) && !"deepseek-reasoner".equals(model)) {
            return json.createObjectNode().put("ok", false).put("error", "不支持的模型");
        }
        if (!configService.hasAiKey(u.getCxUsername())) {
            return json.createObjectNode().put("ok", false).put("error", "请先填写并校验 API Key");
        }
        configService.saveAiModel(u.getCxUsername(), model);
        return json.createObjectNode().put("ok", true);
    }
}
