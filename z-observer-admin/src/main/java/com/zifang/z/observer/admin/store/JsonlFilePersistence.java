package com.zifang.z.observer.admin.store;

import com.zifang.util.json.JsonUtil;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * JSON Lines 文件持久化：一行一条记录，追加写 + 每条 flush。
 *
 * <p>选 JSONL 而不是二进制快照：日志/链路记录本来就是 JSON 报文，单条坏行只丢那一条，
 * 不会像单文件快照那样「写坏一行整库读不回来」。启动回放时容忍单行损坏并计数。
 */
public final class JsonlFilePersistence<T> implements StorePersistence<T> {

    private static final Logger LOG = LogManager.getLogger(JsonlFilePersistence.class);

    private final Path file;
    private final Class<T> type;
    private final AtomicLong corruptLineCount = new AtomicLong();
    private BufferedWriter writer;

    public JsonlFilePersistence(Path file, Class<T> type) {
        if (file == null) {
            throw new IllegalArgumentException("持久化文件路径必填");
        }
        if (type == null) {
            throw new IllegalArgumentException("持久化记录类型必填");
        }
        this.file = file;
        this.type = type;
        try {
            Path parent = file.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            this.writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                    StandardOpenOption.APPEND);
        } catch (IOException | RuntimeException e) {
            throw new UncheckedIOException("无法打开持久化文件: " + file,
                    e instanceof IOException ? (IOException) e : new IOException(e));
        }
    }

    @Override
    public synchronized List<T> loadAll() {
        List<T> out = new ArrayList<T>();
        if (!Files.exists(file)) {
            return out;
        }
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String line;
            int lineNo = 0;
            while ((line = reader.readLine()) != null) {
                lineNo++;
                if (line.trim().isEmpty()) {
                    continue;
                }
                try {
                    T item = JsonUtil.fromJson(line, type);
                    if (item != null) {
                        out.add(item);
                    }
                } catch (RuntimeException e) {
                    corruptLineCount.incrementAndGet();
                    LOG.warn("跳过损坏的持久化记录 {} 第 {} 行: {}", file, Integer.valueOf(lineNo),
                            e.getMessage());
                }
            }
        } catch (IOException e) {
            // 读取失败不应让存储构造失败：调用方可以继续以空内存运行
            throw new UncheckedIOException("读取持久化文件失败: " + file, e);
        }
        return out;
    }

    @Override
    public synchronized void append(T item) {
        if (item == null) {
            return;
        }
        try {
            writer.write(JsonUtil.toJson(item));
            writer.newLine();
            writer.flush();
        } catch (IOException | RuntimeException e) {
            throw new UncheckedIOException("写入持久化文件失败: " + file,
                    e instanceof IOException ? (IOException) e : new IOException(e));
        }
    }

    @Override
    public synchronized void close() {
        if (writer == null) {
            return;
        }
        try {
            writer.flush();
            writer.close();
        } catch (IOException e) {
            throw new UncheckedIOException("关闭持久化文件失败: " + file, e);
        } finally {
            writer = null;
        }
    }

    public Path file() {
        return file;
    }

    public long corruptLineCount() {
        return corruptLineCount.get();
    }
}
