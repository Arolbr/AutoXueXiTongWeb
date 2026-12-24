package com.superstar.web.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 纯计算的额度消费计划器（不碰数据库）：先整体计算方案，全部满足才返回；
 * 否则整案回退到下一优先级，绝不出现“扣了一半再换类型补”的混扣。
 *
 * 优先级：SECTION（指定板块）→ COURSE（指定课程）→ GENERAL（通用课程）。
 */
public final class QuotaPlanner {

    private QuotaPlanner() {}

    public static final class Grant {
        public final long id;
        public final String quotaType;
        public final String targetId;
        public final int total;
        public final int used;
        public final int reserved;

        public Grant(long id, String quotaType, String targetId, int total, int used, int reserved) {
            this.id = id;
            this.quotaType = quotaType;
            this.targetId = targetId == null ? "" : targetId;
            this.total = total;
            this.used = used;
            this.reserved = reserved;
        }

        public int available() {
            return Math.max(0, total - used - reserved);
        }
    }

    public static final class Allocation {
        public final long grantId;
        public final String quotaType;
        public final String targetId;
        public final String courseId;
        public final String modules;

        public Allocation(long grantId, String quotaType, String targetId, String courseId, String modules) {
            this.grantId = grantId;
            this.quotaType = quotaType;
            this.targetId = targetId == null ? "" : targetId;
            this.courseId = courseId;
            this.modules = modules;
        }
    }

    public static final class Plan {
        public final String quotaType;
        public final List<Allocation> allocations;

        public Plan(String quotaType, List<Allocation> allocations) {
            this.quotaType = quotaType;
            this.allocations = allocations;
        }
    }

    public static final class InsufficientQuotaException extends RuntimeException {
        public InsufficientQuotaException(String message) {
            super(message);
        }
    }

    public static Plan plan(List<String> courses, List<String> modules, List<Grant> grants) {
        String modulesCsv = String.join(",", modules);
        Map<Long, Integer> remaining = new LinkedHashMap<>();
        for (Grant g : grants) remaining.put(g.id, g.available());

        // 1) SECTION：所有被选中的板块都必须各自够 courses.size()；任一不足整个方案作废
        boolean sectionsEnough = true;
        Map<String, Integer> sectionAvail = new LinkedHashMap<>();
        for (String m : modules) sectionAvail.put(m, 0);
        for (Grant g : grants) {
            if ("SECTION".equals(g.quotaType) && sectionAvail.containsKey(g.targetId)) {
                sectionAvail.merge(g.targetId, g.available(), Integer::sum);
            }
        }
        for (String m : modules) {
            if (sectionAvail.getOrDefault(m, 0) < courses.size()) {
                sectionsEnough = false;
                break;
            }
        }
        if (sectionsEnough) {
            List<Allocation> alloc = new ArrayList<>();
            Map<Long, Integer> rem = new LinkedHashMap<>(remaining);
            for (String course : courses) {
                for (String m : modules) {
                    Grant pick = null;
                    for (Grant g : grants) {
                        if ("SECTION".equals(g.quotaType) && m.equals(g.targetId) && rem.getOrDefault(g.id, 0) > 0) {
                            pick = g;
                            break;
                        }
                    }
                    if (pick == null) {   // 理论上不会发生，保险起见整案回退
                        sectionsEnough = false;
                        break;
                    }
                    rem.put(pick.id, rem.get(pick.id) - 1);
                    alloc.add(new Allocation(pick.id, "SECTION", m, course, modulesCsv));
                }
                if (!sectionsEnough) break;
            }
            if (sectionsEnough) return new Plan("SECTION", alloc);
        }

        // 2) COURSE：每门课各自需要 1 门对应课程额度；任一课程不足整个方案作废
        List<Allocation> courseAlloc = new ArrayList<>();
        Map<Long, Integer> courseRem = new LinkedHashMap<>(remaining);
        boolean courseEnough = true;
        for (String course : courses) {
            Grant pick = null;
            for (Grant g : grants) {
                if ("COURSE".equals(g.quotaType) && course.equals(g.targetId) && courseRem.getOrDefault(g.id, 0) > 0) {
                    pick = g;
                    break;
                }
            }
            if (pick == null) {
                courseEnough = false;
                break;
            }
            courseRem.put(pick.id, courseRem.get(pick.id) - 1);
            courseAlloc.add(new Allocation(pick.id, "COURSE", course, course, modulesCsv));
        }
        if (courseEnough && !courses.isEmpty()) return new Plan("COURSE", courseAlloc);

        // 3) GENERAL：按课程门数消耗通用额度
        int generalAvail = 0;
        for (Grant g : grants) if ("GENERAL".equals(g.quotaType)) generalAvail += g.available();
        if (generalAvail < courses.size()) {
            // 给出具体缺口，避免用户只看到笼统的“额度不足”却不知道是哪个板块/课程不够
            List<String> shortSections = new ArrayList<>();
            for (String m : modules) {
                int av = sectionAvail.getOrDefault(m, 0);
                if (av < courses.size()) shortSections.add(sectionName(m) + "额度（需要 " + courses.size() + " 门，可用 " + av + " 门）");
            }
            List<String> missingCourseQuota = new ArrayList<>();
            for (String course : courses) {
                boolean ok = false;
                for (Grant g : grants) if ("COURSE".equals(g.quotaType) && course.equals(g.targetId) && g.available() > 0) { ok = true; break; }
                if (!ok) missingCourseQuota.add(course);
            }
            List<String> selectedNames = new ArrayList<>();
            for (String m : modules) selectedNames.add(sectionName(m));
            StringBuilder msg = new StringBuilder("额度不足：");
            if (!shortSections.isEmpty()) msg.append("板块额度不能完整支付：").append(String.join("、", shortSections)).append("；");
            if (!missingCourseQuota.isEmpty()) msg.append("缺少指定课程额度：").append(String.join("、", missingCourseQuota)).append("；");
            msg.append("通用课程额度需要 ").append(courses.size()).append(" 门，当前可用 ").append(generalAvail).append(" 门。");
            msg.append("当前任务板块：").append(String.join("、", selectedNames))
                    .append("（只做视频请确认没有同时勾选文档等其它板块）");
            throw new InsufficientQuotaException(msg.toString());
        }
        List<Allocation> generalAlloc = new ArrayList<>();
        Map<Long, Integer> genRem = new LinkedHashMap<>(remaining);
        for (String course : courses) {
            Grant pick = null;
            for (Grant g : grants) {
                if ("GENERAL".equals(g.quotaType) && genRem.getOrDefault(g.id, 0) > 0) {
                    pick = g;
                    break;
                }
            }
            if (pick == null) throw new InsufficientQuotaException("额度不足：通用课程额度计算异常");
            genRem.put(pick.id, genRem.get(pick.id) - 1);
            generalAlloc.add(new Allocation(pick.id, "GENERAL", "", course, modulesCsv));
        }
        return new Plan("GENERAL", generalAlloc);
    }

    private static String sectionName(String id) {
        switch (id == null ? "" : id) {
            case "video": return "视频";
            case "document": return "文档";
            case "quiz": return "章节测验";
            case "homework": return "作业";
            default: return id == null ? "" : id;
        }
    }
}
