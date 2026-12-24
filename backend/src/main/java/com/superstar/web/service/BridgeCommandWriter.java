package com.superstar.web.service;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedWriter;
import java.util.Map;

/** 统一的 JSONL 命令写入器：同一 writer 的多线程写入不会交错（序列化/写正文/换行/flush 同锁）。 */
final class BridgeCommandWriter {
    private BridgeCommandWriter() {}

    static boolean write(ObjectMapper json, BufferedWriter w, Map<String, Object> cmd) {
        if (w == null) return false;
        try {
            synchronized (w) {
                w.write(json.writeValueAsString(cmd));
                w.write("\n");
                w.flush();
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
