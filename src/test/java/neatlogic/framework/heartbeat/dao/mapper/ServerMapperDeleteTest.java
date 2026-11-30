package neatlogic.framework.heartbeat.dao.mapper;

import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.SqlCommandType;
import org.apache.ibatis.reflection.ParamNameResolver;
import org.apache.ibatis.scripting.defaults.DefaultParameterHandler;
import org.apache.ibatis.session.Configuration;
import org.junit.Test;

import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/** 解析真实 MyBatis 映射并绑定 JDBC 参数，验证节点删除的保护条件和参数一致性。 */
public class ServerMapperDeleteTest {

    /** 删除语句必须在数据库中校验停机状态，不能只依赖请求前的节点查询。 */
    @Test
    public void stoppedNodeDeleteChecksStatusAndBindsServerId() throws Exception {
        assertDelete("deleteStoppedServerByServerId",
                "DELETE FROM `server_status` WHERE `server_id` = ? AND `status` = 'stop'", 1);
    }

    /** 双向清理必须整体受节点不存在条件约束，避免重新注册后清理新计数。 */
    @Test
    public void counterDeleteProtectsReregisteredNodeAndBindsBothDirections() throws Exception {
        assertDelete("deleteCounterByServerId",
                "DELETE FROM `server_counter` WHERE (`from_server_id` = ? OR `to_server_id` = ?)"
                        + " AND NOT EXISTS (SELECT 1 FROM `server_status` WHERE `server_id` = ?)", 3);
    }

    /** 恢复心跳时按实际类型绑定分组和节点 ID，避免非空分组导致整数转换异常。 */
    @Test
    public void heartbeatUpdateBindsStringGroupAndIntegerId() throws Exception {
        Configuration configuration = new Configuration();
        String resource = "neatlogic/framework/heartbeat/dao/mapper/ServerMapper.xml";
        try (InputStream stream = getClass().getClassLoader().getResourceAsStream(resource)) {
            assertNotNull(stream);
            new XMLMapperBuilder(stream, configuration, resource, configuration.getSqlFragments()).parse();
        }
        String method = "updateServerHeartbeatTimeAndServerGroupByServerId";
        Object parameters = new ParamNameResolver(configuration, ServerMapper.class.getMethod(method, int.class, String.class))
                .getNamedParams(new Object[]{27, "heartbeat-test-group"});
        MappedStatement statement = configuration.getMappedStatement(ServerMapper.class.getName() + "." + method);
        BoundSql boundSql = statement.getBoundSql(parameters);
        assertEquals(SqlCommandType.UPDATE, statement.getSqlCommandType());
        assertEquals(2, boundSql.getParameterMappings().size());

        // 使用真实参数处理器校验 JDBC 绑定方法，单纯生成 SQL 无法发现类型处理器选错的问题。
        List<Object> boundValues = new ArrayList<>();
        PreparedStatement preparedStatement = (PreparedStatement) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{PreparedStatement.class}, (proxy, calledMethod, args) -> {
                    assertEquals(boundValues.isEmpty() ? "setString" : "setInt", calledMethod.getName());
                    assertEquals(boundValues.size() + 1, args[0]);
                    boundValues.add(args[1]);
                    return null;
                });
        new DefaultParameterHandler(statement, parameters, boundSql).setParameters(preparedStatement);
        assertEquals(List.of("heartbeat-test-group", 27), boundValues);
    }

    /** 使用接口的真实参数注解生成参数映射，确保 XML 占位符能绑定到同一个节点 ID。 */
    private void assertDelete(String method, String expectedSql, int expectedParameterCount) throws Exception {
        Configuration configuration = new Configuration();
        String resource = "neatlogic/framework/heartbeat/dao/mapper/ServerMapper.xml";
        try (InputStream stream = getClass().getClassLoader().getResourceAsStream(resource)) {
            assertNotNull(stream);
            new XMLMapperBuilder(stream, configuration, resource, configuration.getSqlFragments()).parse();
        }
        Integer serverId = 27;
        Object parameters = new ParamNameResolver(configuration, ServerMapper.class.getMethod(method, Integer.class))
                .getNamedParams(new Object[]{serverId});
        MappedStatement statement = configuration.getMappedStatement(ServerMapper.class.getName() + "." + method);
        BoundSql boundSql = statement.getBoundSql(parameters);
        assertEquals(SqlCommandType.DELETE, statement.getSqlCommandType());
        assertTrue(statement.isFlushCacheRequired());
        assertEquals(expectedSql, boundSql.getSql().replaceAll("\\s+", " ").trim());
        assertEquals(expectedParameterCount, boundSql.getParameterMappings().size());

        // 仅替代 JDBC 参数接收端，不执行 SQL 或连接业务数据库。
        List<Integer> boundValues = new ArrayList<>();
        PreparedStatement preparedStatement = (PreparedStatement) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{PreparedStatement.class}, (proxy, calledMethod, args) -> {
                    assertEquals("setInt", calledMethod.getName());
                    assertEquals(boundValues.size() + 1, args[0]);
                    boundValues.add((Integer) args[1]);
                    return null;
                });
        new DefaultParameterHandler(statement, parameters, boundSql).setParameters(preparedStatement);
        assertEquals(expectedParameterCount, boundValues.size());
        for (Integer boundValue : boundValues) {
            assertEquals(serverId, boundValue);
        }
    }
}
