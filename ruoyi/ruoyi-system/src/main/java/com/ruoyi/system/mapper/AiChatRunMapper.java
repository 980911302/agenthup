package com.ruoyi.system.mapper;

import com.ruoyi.system.domain.AiChatRun;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Map;

/** AI 对话运行 Mapper。 */
public interface AiChatRunMapper
{
    int insertAiChatRun(AiChatRun run);

    AiChatRun selectAiChatRunById(@Param("runId") String runId);

    AiChatRun selectByClientRequest(@Param("userId") Long userId,
                                    @Param("clientRequestId") String clientRequestId);

    AiChatRun selectActiveBySession(@Param("sessionId") String sessionId);

    AiChatRun selectLatestBySession(@Param("sessionId") String sessionId);

    List<AiChatRun> selectByRunIds(@Param("runIds") List<String> runIds);

    int markRunning(@Param("runId") String runId, @Param("workerId") String workerId,
                    @Param("now") java.util.Date now);

    int markFinalizing(@Param("runId") String runId, @Param("workerId") String workerId,
                       @Param("now") java.util.Date now);

    int updateHeartbeat(@Param("runId") String runId, @Param("workerId") String workerId,
                        @Param("now") java.util.Date now);

    /**
     * 给「已入队但还没被 worker 认领」的 run 续期心跳。
     *
     * <p>不能用 {@link #updateHeartbeat}:它的 where 要求 {@code worker_id = ?},
     * 而入队阶段 worker_id 仍是 null(由 markRunning 才写入)。
     *
     * <p>为什么必须续期:stale 扫描的判定是
     * {@code coalesce(heartbeat_time, create_time) < staleBefore},且把 QUEUED 也算在内。
     * 这个扫描同时承担两个职责 —— 回收「进程崩溃遗留的 QUEUED 行」,以及回收「worker 卡死的
     * RUNNING 行」。若不给排队中的 run 续期,只要排队时长超过 stale-timeout(默认 120s,
     * 而 core-pool-size 默认只有 4、queue-capacity 200),健康进程里排队等待的 run 就会被
     * 任何实例误判为 «worker 已死» 并终结 —— 用户看到的是「执行节点心跳超时」。
     */
    int touchPendingHeartbeat(@Param("runId") String runId, @Param("now") java.util.Date now);

    int requestCancel(@Param("runId") String runId);

    int completeRun(@Param("runId") String runId,
                    @Param("status") String status,
                    @Param("errorCode") String errorCode,
                    @Param("errorMessage") String errorMessage,
                    @Param("requestMessageId") Long requestMessageId,
                    @Param("responseMessageId") Long responseMessageId,
                    @Param("now") java.util.Date now);

    int updateLastEventSeq(@Param("runId") String runId, @Param("seq") long seq);

    /** 投影成功后同时推进发布高水位与可恢复快照高水位。 */
    int advanceSnapshotSeq(@Param("runId") String runId,
                           @Param("lastEventSeq") long lastEventSeq,
                           @Param("snapshotSeq") long snapshotSeq);

    /** USER 消息落库后立即精确绑定，运行中快照也可恢复用户输入。 */
    int bindRequestMessage(@Param("runId") String runId,
                           @Param("requestMessageId") Long requestMessageId);

    int unbindMessageIdsBySession(@Param("sessionId") String sessionId);

    /** 物理删除某会话的全部运行记录(删除会话时调用)。 */
    int deleteBySessionId(@Param("sessionId") String sessionId);

    /**
     * 心跳超时判定。heartbeat_time / create_time 都由应用写入 Java Date,
     * 与 staleBefore 同一时钟,用 coalesce 比较即可。
     */
    int markStaleInterrupted(@Param("staleBefore") java.util.Date staleBefore,
                             @Param("now") java.util.Date now);

    List<AiChatRun> selectStaleActive(@Param("staleBefore") java.util.Date staleBefore);

    int markWorkerInterrupted(@Param("workerId") String workerId,
                              @Param("now") java.util.Date now);

    List<AiChatRun> selectActiveByWorker(@Param("workerId") String workerId);

    // 测试专用：H2 建表/删表，生产运行不触发。
    void createTableForTest();

    void dropTableForTest();

    /**
     * 任务健康度(首页)。
     * @return map keys: succeeded / failed / interrupted / cancelled / queued / running / finalizing / total
     */
    Map<String, Object> selectRunHealth(@Param("since") java.util.Date since);

    /**
     * 终态任务的平均耗时(毫秒),仅 SUCCEEDED/FAILED。
     * @return map keys: avgMs / sampleCount
     */
    Map<String, Object> selectRunDuration(@Param("since") java.util.Date since);
}
