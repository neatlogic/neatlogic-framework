package neatlogic.framework.mq.dao.mapper;

import neatlogic.framework.common.config.Config;
import neatlogic.framework.dao.plugin.CompressHandler;
import neatlogic.framework.mq.dto.SubscribeNodeDiagnosticVo;
import neatlogic.framework.mq.dto.SubscribeNodeVo;
import neatlogic.framework.mq.dto.SubscribeVo;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.Assume;
import org.junit.Test;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Statement;
import java.util.Date;
import java.util.List;

import static org.junit.Assert.*;

/** 使用显式提供的空 MySQL 测试库执行真实 DDL 和 Mapper。 */
public class SubscribeNodeMapperIntegrationTest {
    /** 验证版本、停用与排除投影、节点恢复、诊断查询及清理。 */
    @Test
    public void policyAndDiagnosticMappings() throws Exception {
        String jdbcUrl = System.getProperty("mq.subscribe.integration.jdbc");
        Assume.assumeTrue("未提供空 MySQL 测试库", jdbcUrl != null);
        UnpooledDataSource dataSource = new UnpooledDataSource("com.mysql.cj.jdbc.Driver", jdbcUrl, "root", "");
        initializeSchema(dataSource);
        Configuration configuration = new Configuration(
                new Environment("mq-subscribe-test", new JdbcTransactionFactory(), dataSource));
        configuration.getTypeAliasRegistry().registerAlias("CompressHandler", CompressHandler.class);
        readMapper(configuration, "MqSubscribeMapper");
        readMapper(configuration, "MqSubscribeNodeMapper");
        SqlSessionFactory factory = new SqlSessionFactoryBuilder().build(configuration);
        try (SqlSession session = factory.openSession()) {
            MqSubscribeMapper subscriptions = session.getMapper(MqSubscribeMapper.class);
            MqSubscribeNodeMapper nodes = session.getMapper(MqSubscribeNodeMapper.class);
            assertNull(nodes.getNodeExclusion(101));
            assertEquals(2, subscriptions.listActiveSubscriptions().size());

            SubscribeNodeVo policy = new SubscribeNodeVo();
            policy.setServerId(101);
            policy.setIsExcluded(1);
            policy.setLcu("tester");
            nodes.ensureNodePolicy(policy);
            assertEquals(0, nodes.lockNodeRevision(101));
            nodes.updateNodePolicy(policy);
            nodes.ensureNodePolicy(policy);
            assertEquals(1, nodes.lockNodeRevision(101));
            assertEquals(Integer.valueOf(1), nodes.getNodeExclusion(101));
            assertNotNull(nodes.listNodePolicies().get(0).getLcd());

            SubscribeNodeDiagnosticVo firstFailure = failure(101, 1L, 1000);
            nodes.upsertDiagnostic(firstFailure);
            nodes.upsertDiagnostic(failure(102, 1L, 1000));
            nodes.upsertDiagnostic(failure(102, 2L, 1000));
            assertEquals(1, nodes.countUnresolvedBySubscribeIdList(List.of(1L)).get(0).getUnresolvedCount());

            policy.setIsExcluded(0);
            nodes.updateNodePolicy(policy);
            assertEquals(2, nodes.lockNodeRevision(101));
            assertEquals(2, nodes.countUnresolvedBySubscribeIdList(List.of(1L)).get(0).getUnresolvedCount());

            nodes.upsertDiagnostic(failure(101, 1L, 2000));
            firstFailure.setRecoveredAt(new Date(3000));
            nodes.markRecovered(firstFailure);
            SubscribeNodeDiagnosticVo recorded = nodes.searchDiagnostic(firstFailure).get(0);
            assertEquals(new Date(1000), recorded.getFirstFailedAt());
            assertEquals(new Date(2000), recorded.getLastFailedAt());
            assertEquals(new Date(3000), recorded.getRecoveredAt());
            assertEquals("timeout", recorded.getReason());
            nodes.upsertDiagnostic(failure(101, 1L, 4000));
            recorded = nodes.searchDiagnostic(firstFailure).get(0);
            assertEquals(new Date(4000), recorded.getFirstFailedAt());
            assertNull(recorded.getRecoveredAt());

            SubscribeVo disabled = new SubscribeVo();
            disabled.setId(2L);
            disabled.setIsActive(0);
            subscriptions.updateSubscribeActive(disabled);
            SubscribeVo systemDefinition = new SubscribeVo();
            systemDefinition.setId(200L);
            systemDefinition.setName("second");
            systemDefinition.setDescription("mq.test.description");
            systemDefinition.setIsActive(1);
            systemDefinition.setHandler("kafka");
            // 独立 JDBC 测试未加载应用配置，设置压缩处理器需要的开关。
            Field enableGzip = Config.class.getDeclaredField("ENABLE_GZIP");
            enableGzip.setAccessible(true);
            Object originalGzip = enableGzip.get(null);
            try {
                enableGzip.set(null, false);
                subscriptions.syncSystemSubscribe(systemDefinition);
            } finally {
                enableGzip.set(null, originalGzip);
            }
            assertEquals(Integer.valueOf(0), subscriptions.getSubscribeById(2L).getIsActive());
            assertEquals("mq.test.description", subscriptions.getSubscribeById(2L).getStoredDescription());
            assertTrue(nodes.countUnresolvedBySubscribeIdList(List.of(2L)).isEmpty());
            assertEquals(0, nodes.searchDiagnostic(failure(102, 2L, 1000)).get(0).getIsActive());

            nodes.deleteDiagnosticsOfSubscribe(1L);
            subscriptions.deleteSubscribeById(1L);
            assertEquals(0, nodes.searchDiagnosticCount(firstFailure));
            assertNull(subscriptions.lockSubscribeById(1L));
            session.commit();
        }
    }

    /** 创建测试所需的最小订阅表并运行当天迁移，已有订阅表时直接失败。 */
    private void initializeSchema(UnpooledDataSource dataSource) throws Exception {
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement();
             InputStream migration = getClass().getResourceAsStream(
                     "/neatlogic/resources/framework/changelog/2026-12-09/neatlogic_tenant.sql")) {
            assertNotNull(migration);
            statement.execute("CREATE TABLE mq_subscribe (id BIGINT PRIMARY KEY, name VARCHAR(50) UNIQUE, "
                    + "class_name VARCHAR(255), topic_name VARCHAR(50), is_durable TINYINT, description VARCHAR(255), "
                    + "is_active TINYINT, error TEXT, config TEXT, server_id INT, handler VARCHAR(50))");
            statement.execute("INSERT INTO mq_subscribe (id, name, topic_name, is_active, handler) "
                    + "VALUES (1, 'first', 'topic', 1, 'kafka'), (2, 'second', 'topic', 1, 'kafka')");
            String sql = new String(migration.readAllBytes(), StandardCharsets.UTF_8);
            for (String command : sql.split(";")) {
                if (!command.isBlank()) {
                    statement.execute(command);
                }
            }
        }
    }

    /** 加载项目里的真实 XML，同时检查语句和公共片段可解析。 */
    private void readMapper(Configuration configuration, String name) throws Exception {
        String resource = "neatlogic/framework/mq/dao/mapper/" + name + ".xml";
        try (InputStream stream = getClass().getClassLoader().getResourceAsStream(resource)) {
            assertNotNull(stream);
            new XMLMapperBuilder(stream, configuration, resource, configuration.getSqlFragments()).parse();
        }
    }

    /** 创建一个指定节点及订阅的测试诊断。 */
    private SubscribeNodeDiagnosticVo failure(int serverId, long subscribeId, long failedAt) {
        SubscribeNodeDiagnosticVo row = new SubscribeNodeDiagnosticVo();
        row.setServerId(serverId);
        row.setSubscribeId(subscribeId);
        row.setSubscribeName("test-subscription");
        row.setTopicName("topic");
        row.setHandler("kafka");
        row.setStage("create");
        row.setExceptionType("org.apache.kafka.common.errors.TimeoutException");
        row.setReason("timeout");
        row.setFirstFailedAt(new Date(failedAt));
        row.setLastFailedAt(new Date(failedAt));
        return row;
    }
}
