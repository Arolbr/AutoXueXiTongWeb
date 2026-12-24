package com.superstar.web.service;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 同一门学习通课程返回多个教学班（相同 courseId、不同 clazzId）时的去重回归。 */
class CourseDedupeTest {

    private static Map<String, String> c(String key, String title) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("key", key); m.put("title", title); m.put("pending", "");
        return m;
    }

    @Test
    void sameCourseIdKeepsNewerClazzAndDoesNotCreateDuplicate() {
        List<Map<String, String>> out = CourseService.dedupeByCourse(List.of(
                c("244776863:145334073", "遗传学"),
                c("230164868:152351393", "气排球"),
                c("244776863:152240041", "遗传学"),
                c("254549468:127224020", "高等数学"),
                c("254549468:125657530", "高等数学")
        ));
        assertEquals(3, out.size());
        assertEquals("244776863:152240041", out.get(0).get("key"));
        assertEquals("遗传学", out.get(0).get("title"));
        assertEquals("230164868:152351393", out.get(1).get("key"));
        assertEquals("254549468:127224020", out.get(2).get("key"));
        assertEquals("高等数学", out.get(2).get("title"));
        assertEquals(3, out.stream().map(m -> m.get("title")).distinct().count());
    }

    @Test
    void differentCourseIdWithSameTitleIsPreservedAndOldKeysSafe() {
        List<Map<String, String>> items = new ArrayList<>();
        items.add(c("100:1", "高等数学"));
        items.add(c("101:2", "高等数学"));
        items.add(c("102:5", "大学外语一"));
        items.add(c("102:9", "大学外语一"));
        items.add(c("weirdkey", "旧格式"));
        items.add(c("weirdkey", "旧格式重复"));
        List<Map<String, String>> out = CourseService.dedupeByCourse(items);
        assertEquals(4, out.size(), "不同 courseId 同名课程不能误合并，无冒号 key 去重");
        assertEquals("102:9", out.stream().filter(m -> m.get("key").startsWith("102:")).findFirst().orElseThrow().get("key"));
        assertEquals("100:1", out.get(0).get("key"));
        assertEquals("101:2", out.get(1).get("key"));
        assertTrue(CourseService.dedupeByCourse(null).isEmpty());
    }
}
