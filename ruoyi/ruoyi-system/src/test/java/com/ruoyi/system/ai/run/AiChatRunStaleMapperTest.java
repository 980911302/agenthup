package com.ruoyi.system.ai.run;

import com.ruoyi.system.domain.AiChatRun;
import com.ruoyi.system.mapper.AiChatRunMapper;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.Date;

import static org.assertj.core.api.Assertions.assertThat;

class AiChatRunStaleMapperTest
{
    @Test
    void markStaleInterrupted_writesFinishedTimeAsNowNotCutoff()
    {
        org.h2.jdbcx.JdbcConnectionPool dataSource = org.h2.jdbcx.JdbcConnectionPool.create(
                "jdbc:h2:mem:run_stale_" + System.nanoTime()
                        + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        Configuration configuration = new Configuration(new Environment(
                "test", new JdbcTransactionFactory(), dataSource));
        try (InputStream in = getClass().getResourceAsStream("/mapper/system/AiChatRunMapper.xml"))
        {
            new XMLMapperBuilder(in, configuration, "AiChatRunMapper.xml",
                    configuration.getSqlFragments()).parse();
        }
        catch (Exception e)
        {
            throw new AssertionError(e);
        }

        try (SqlSession session = new SqlSessionFactoryBuilder().build(configuration).openSession(true))
        {
            AiChatRunMapper mapper = session.getMapper(AiChatRunMapper.class);
            mapper.createTableForTest();

            Date created = new Date(System.currentTimeMillis() - 10 * 60 * 1000L);
            Date staleBefore = new Date(System.currentTimeMillis() - 2 * 60 * 1000L);
            Date now = new Date();

            AiChatRun run = new AiChatRun();
            run.setRunId("run-stale");
            run.setSessionId("sess-1");
            run.setAgentId(1L);
            run.setUserId(8L);
            run.setClientRequestId("c1");
            run.setActiveKey("sess-1");
            run.setStatus(ChatRunStatus.RUNNING);
            run.setInputText("hi");
            run.setCreateTime(created);
            run.setUpdateTime(created);
            mapper.insertAiChatRun(run);

            int n = mapper.markStaleInterrupted(staleBefore, now);
            assertThat(n).isEqualTo(1);
            AiChatRun saved = mapper.selectAiChatRunById("run-stale");
            assertThat(saved.getStatus()).isEqualTo(ChatRunStatus.INTERRUPTED);
            assertThat(saved.getActiveKey()).isNull();
            assertThat(Math.abs(saved.getFinishedTime().getTime() - now.getTime())).isLessThan(2000);
            assertThat(Math.abs(saved.getFinishedTime().getTime() - staleBefore.getTime()))
                    .isGreaterThan(60_000);
        }
        finally
        {
            dataSource.dispose();
        }
    }

    /**
     * 回归:排队中的 run 必须能被续期心跳救回来。
     *
     * <p>stale 扫描把 QUEUED 也算在内 —— 它同时承担「回收进程崩溃遗留的 QUEUED 行」这一职责,
     * 所以不能简单地把它排除。而 QUEUED 行的 {@code heartbeat_time} 是 null,
     * 判定会退回用 {@code create_time}:于是健康进程里排队超过 stale-timeout 的 run
     * 会被任何实例误判为 «worker 已死» 并终结,用户看到「执行节点心跳超时」。
     *
     * <p>{@code touchPendingHeartbeat} 就是给这些 run 续期用的。本测试钉住两件事:
     * 未续期时它确实落在 stale 集合里(误杀来源),续期后就不再被扫到。
     */
    @Test
    void touchPendingHeartbeat_rescuesQueuedRunFromStaleScan()
    {
        org.h2.jdbcx.JdbcConnectionPool dataSource = org.h2.jdbcx.JdbcConnectionPool.create(
                "jdbc:h2:mem:run_pending_" + System.nanoTime()
                        + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        Configuration configuration = new Configuration(new Environment(
                "test", new JdbcTransactionFactory(), dataSource));
        try (InputStream in = getClass().getResourceAsStream("/mapper/system/AiChatRunMapper.xml"))
        {
            new XMLMapperBuilder(in, configuration, "AiChatRunMapper.xml",
                    configuration.getSqlFragments()).parse();
        }
        catch (Exception e)
        {
            throw new AssertionError(e);
        }

        try (SqlSession session = new SqlSessionFactoryBuilder().build(configuration).openSession(true))
        {
            AiChatRunMapper mapper = session.getMapper(AiChatRunMapper.class);
            mapper.createTableForTest();

            Date longAgo = new Date(System.currentTimeMillis() - 10 * 60 * 1000L);
            Date staleBefore = new Date(System.currentTimeMillis() - 2 * 60 * 1000L);

            AiChatRun queued = new AiChatRun();
            queued.setRunId("run-queued");
            queued.setSessionId("sess-2");
            queued.setAgentId(1L);
            queued.setUserId(8L);
            queued.setClientRequestId("c2");
            queued.setActiveKey("sess-2");
            // 入队阶段:状态 QUEUED、worker_id 仍为 null、heartbeat_time 仍为 null
            queued.setStatus(ChatRunStatus.QUEUED);
            queued.setInputText("hi");
            queued.setCreateTime(longAgo);
            queued.setUpdateTime(longAgo);
            mapper.insertAiChatRun(queued);

            // 未续期时它确实落在 stale 集合里 —— 这正是误杀的来源
            assertThat(mapper.selectStaleActive(staleBefore))
                    .extracting(AiChatRun::getRunId).contains("run-queued");

            mapper.touchPendingHeartbeat("run-queued", new Date());

            // 续期之后不再被判为 stale,批量收敛也碰不到它,状态仍是排队中
            assertThat(mapper.selectStaleActive(staleBefore))
                    .extracting(AiChatRun::getRunId).doesNotContain("run-queued");
            assertThat(mapper.markStaleInterrupted(staleBefore, new Date())).isZero();
            assertThat(mapper.selectAiChatRunById("run-queued").getStatus())
                    .isEqualTo(ChatRunStatus.QUEUED);
        }
        finally
        {
            dataSource.dispose();
        }
    }
}
