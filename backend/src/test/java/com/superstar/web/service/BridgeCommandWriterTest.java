package com.superstar.web.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/** stdin 并发写回归：多线程同时发送 start_ack / captcha / deny，输出必须是完整可解析的 JSONL。 */
class BridgeCommandWriterTest {
    @Test
    void concurrentWritesStayValidJsonLines() throws Exception {
        ObjectMapper json = new ObjectMapper();
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        BufferedWriter w = new BufferedWriter(new OutputStreamWriter(bos, StandardCharsets.UTF_8));
        int threads = 12, per = 40;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch gate = new CountDownLatch(1);
        List<Future<Boolean>> fs = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            final int id = t;
            fs.add(pool.submit(() -> {
                gate.await();
                for (int i = 0; i < per; i++) {
                    Map<String, Object> cmd = switch (id % 3) {
                        case 0 -> Map.of("cmd", "start_ack", "executionId", "e" + id, "ok", true);
                        case 1 -> Map.of("cmd", "captcha", "value", "验证码" + id + "-" + i);
                        default -> Map.of("cmd", "deny", "modules", List.of("video", "document"));
                    };
                    if (!BridgeCommandWriter.write(json, w, cmd)) return false;
                }
                return true;
            }));
        }
        gate.countDown();
        for (Future<Boolean> f : fs) assertTrue(f.get());
        pool.shutdown();
        String[] lines = bos.toString(StandardCharsets.UTF_8).split("\n");
        assertEquals(threads * per, lines.length);
        for (String line : lines) {
            JsonNode n = json.readTree(line);
            assertTrue(n.hasNonNull("cmd"), "损坏的行: " + line);
        }
    }
}
