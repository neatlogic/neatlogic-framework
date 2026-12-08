package neatlogic.framework.dao.plugin;

import neatlogic.framework.common.config.Config;
import org.apache.ibatis.builder.StaticSqlSource;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.SqlCommandType;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.RowBounds;
import org.junit.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Collections;

import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

/** 动态 SQL 嵌套读取元数据后，外层查询仍需保留结果类型和审计上下文。 */
public class NestedQueryStatementContextTest {
    /** 内层元数据读取完成后继续处理外层结果。 */
    @Test
    public void retainsOuterResultMapping() throws Throwable {
        assertRestoresOuterStatement(new ModifyResultMapTypeHandlerInterceptor());
    }

    /** 内层元数据读取完成后继续审计外层 SQL。 */
    @Test
    public void retainsOuterAuditStatement() throws Throwable {
        Object previous = ReflectionTestUtils.getField(Config.class, "DATASOURCE_EXCEPTION_AUDIT");
        try {
            ReflectionTestUtils.setField(Config.class, "DATASOURCE_EXCEPTION_AUDIT", 1);
            assertRestoresOuterStatement(new ExceptionAuditInterceptor());
        } finally {
            ReflectionTestUtils.setField(Config.class, "DATASOURCE_EXCEPTION_AUDIT", previous);
        }
    }

    /** 模拟 MyBatis 执行期间由动态 SQL 触发的第二次查询。 */
    @SuppressWarnings("unchecked")
    private void assertRestoresOuterStatement(Interceptor interceptor) throws Throwable {
        ThreadLocal<MappedStatement> context = (ThreadLocal<MappedStatement>) ReflectionTestUtils
                .getField(interceptor.getClass(), "mappedStatementThreadLocal");
        Configuration configuration = new Configuration();
        StaticSqlSource source = new StaticSqlSource(configuration, "SELECT 1");
        MappedStatement outer = new MappedStatement.Builder(configuration, "outer", source, SqlCommandType.SELECT).build();
        MappedStatement inner = new MappedStatement.Builder(configuration, "metadata", source, SqlCommandType.SELECT).build();
        Method query = Executor.class.getMethod("query", MappedStatement.class, Object.class,
                RowBounds.class, ResultHandler.class);
        Executor metadataExecutor = (Executor) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{Executor.class}, (proxy, method, args) -> {
                    assertSame(inner, context.get());
                    return Collections.emptyList();
                });
        Executor resourceExecutor = (Executor) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{Executor.class}, (proxy, method, args) -> {
                    assertSame(outer, context.get());
                    interceptor.intercept(new Invocation(metadataExecutor, query,
                            new Object[]{inner, null, RowBounds.DEFAULT, null}));
                    assertSame(outer, context.get());
                    return Collections.emptyList();
                });
        interceptor.intercept(new Invocation(resourceExecutor, query, new Object[]{outer, null, RowBounds.DEFAULT, null}));
        assertNull(context.get());
    }
}
