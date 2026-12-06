package com.superstar.web.service;

import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 高级设置的表单 schema：前端照着渲染成开关/数字/下拉，
 * 用户不需要知道 ini 长什么样（也没机会写错）。
 */
@Component
public class SettingsSchema {

    public record Field(String key, String section, String label, String type,
                        Object def, Object[] options, String help) {}

    public static final List<Field> FIELDS = List.of(
            // 视频
            new Field("video.engine", "video", "视频引擎", "select", "auto",
                    new Object[]{"auto", "api", "browser"},
                    "auto=先接口上报、失败自动回落浏览器（推荐）／api=只上报／browser=真实播放"),
            new Field("video.concurrency", "video", "视频并发路数", "select", 3,
                    new Object[]{1, 2, 3, 4, 5},
                    "仅接口模式生效；路数越多越快，但更容易触发风控（建议 3）"),
            new Field("video.playback_rate", "video", "播放倍速", "select", 2.0,
                    new Object[]{1.0, 1.5, 2.0, 2.5},
                    "只对浏览器播放生效；接口模式固定按 1.0x 上报（服务端按真实时间校验增量）"),
            new Field("video.headless", "video", "后台运行浏览器", "bool", true, null,
                    "关闭后会弹出真实浏览器窗口，方便观察"),
            new Field("video.idle_timeout", "video", "无进度超时（秒）", "number", 240, null,
                    "连续这么久没有任何进度就放弃本节"),
            // 任务
            new Field("task.skip_finished", "task", "跳过已完成任务点", "bool", true, null, ""),
            // 下面两项真正读的是 [homework] 段（superstar.config.HomeworkCfg），
            // 写到 [task] 段等于没写 —— 以前就是错的，这里纠正段名
            new Field("homework.min_remaining_hours", "homework", "距截止小于 N 小时跳过", "number", 0, null,
                    "0 = 不限制"),
            new Field("task.course_delay_min", "task", "章节间隔最小值（秒）", "number", 2, null,
                    "值越大越像真人，但更慢"),
            // 测验
            new Field("quiz.auto_submit", "quiz", "章节测验自动提交", "bool", true, null,
                    "关闭后只作答不提交"),
            new Field("homework.min_score_ratio", "homework", "最低得分率（低于则重做）", "number", 0, null,
                    "0 = 不限制"),
            // AI
            new Field("ai.accuracy", "ai", "答案采纳阈值", "number", 0.85, null,
                    "越低越容易填、越高越保守（0.5~0.95）"),
            new Field("ai.verify_rounds", "ai", "AI 复查轮数", "select", 2,
                    new Object[]{0, 1, 2, 3}, "三票取多数，0 = 关闭"),
            new Field("ai.review_max_rounds", "ai", "单题最多复查轮数", "number", 10, null,
                    "投票制上限"),
            // 运行
            new Field("runtime.max_minutes_per_course", "runtime", "单课时间上限（分钟）", "number", 90, null,
                    "0 = 不限制"),            new Field("runtime.lanes_foreground", "runtime", "非视频泳道可切前台", "bool", true, null,
                    "关闭后全部后台跑，视频更稳"),
            // 网络
            new Field("network.timeout", "network", "请求超时（秒）", "number", 20, null, ""),
            new Field("network.retries", "network", "请求重试次数", "number", 3, null, ""),
            new Field("network.proxy", "network", "代理地址", "text", "", null,
                    "留空 = 直连；形如 http://127.0.0.1:7890"),
            // 界面
            new Field("ui.background", "ui", "背景图", "select", "yppp",
                    new Object[]{"yppp", "none"},
                    "yppp=api.yppp.net 随机二次元图（默认）｜none=关闭背景。"
                            + "任意页面右下角都能点「换一张」")
    );

    public List<Map<String, Object>> list() {
        return FIELDS.stream().map(f -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", f.key());
            m.put("section", f.section());
            m.put("label", f.label());
            m.put("type", f.type());
            m.put("def", f.def());
            m.put("options", f.options());
            m.put("help", f.help());
            return m;
        }).toList();
    }

    /**
     * 高级设置白名单：只有这里声明过的键才允许落库 / 进 ini。
     * 这条白名单不是「可选的安全设施」——它是唯一挡住下面两件事的东西：
     *   1) adv 里塞 ai.api_key 之类的明文 Key，绕过 ConfigService 的加密落库；
     *   2) adv 里塞任意 section.key，往生成的 ini 里注入配置。
     */
    public static final java.util.Set<String> ALLOWED_KEYS =
            FIELDS.stream().map(Field::key).collect(java.util.stream.Collectors.toUnmodifiableSet());
}
