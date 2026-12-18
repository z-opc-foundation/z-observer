package com.zifang.z.observer.admin.store;

import java.util.List;

/**
 * 存储落盘接口（日志/链路可插拔持久化）。
 *
 * <p>内存环形缓冲仍是查询与淘汰的主实现；持久化只负责「写一条追加记录」和
 * 「启动时把已有记录读回来」。读回来的记录由存储调用内部回放路径重建索引/缓冲，
 * 不会再次写盘。
 */
public interface StorePersistence<T> extends AutoCloseable {

    /** 读取全部已持久化记录（按写入顺序）。损坏记录应跳过而不是让启动失败。 */
    List<T> loadAll();

    /** 追加一条记录并落盘。失败抛运行时异常，由存储层计数隔离。 */
    void append(T item);

    @Override
    void close();
}
