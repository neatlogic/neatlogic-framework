package neatlogic.framework.mq.core;

import neatlogic.framework.asynchronization.threadlocal.TenantContext;
import neatlogic.framework.common.config.Config;
import neatlogic.framework.mq.dao.mapper.MqSubscribeMapper;
import neatlogic.framework.mq.dao.mapper.MqSubscribeNodeMapper;
import neatlogic.framework.mq.dto.HealthcheckResultVo;
import neatlogic.framework.mq.dto.SubscribeNodeDiagnosticVo;
import neatlogic.framework.mq.dto.SubscribeVo;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.*;

import static org.junit.Assert.*;

/** 使用两个节点和两个租户的替身验证排除、重连及诊断的作用范围。 */
public class SubscribeManagerTest {
    private static final String BROKER = "test-subscription-node-broker";
    private final int originalServerId = Config.SCHEDULE_SERVER_ID;
    private final TestHandler handler = new TestHandler();
    private final Set<String> exclusions = new HashSet<>();
    private final Map<String, List<SubscribeVo>> subscriptions = new HashMap<>();
    private final Map<String, SubscribeNodeDiagnosticVo> diagnostics = new HashMap<>();
    private Map<String, IMqHandler> handlers;
    private SubscribeManager firstNode;
    private SubscribeManager secondNode;
    private boolean rejectPolicyRead;
    private boolean rejectDiagnosticWrite;

    @Before
    @SuppressWarnings("unchecked")
    public void setUp() throws Exception {
        Field registry = MqHandlerFactory.class.getDeclaredField("componentMap");
        registry.setAccessible(true);
        handlers = (Map<String, IMqHandler>) registry.get(null);
        handlers.put(BROKER, handler);
        firstNode = buildManager();
        secondNode = buildManager();
    }

    @After
    public void tearDown() {
        handlers.remove(BROKER);
        Config.SCHEDULE_SERVER_ID = originalServerId;
        TenantContext.get().release();
    }

    /** 受限节点失败时，另一节点保有消费者；恢复一条诊断时保留另一条失败。 */
    @Test
    public void nodeFailureAndRecoveryAreIndependent() {
        SubscribeVo first = subscription(1L);
        SubscribeVo second = subscription(2L);
        subscriptions.put("A", List.of(first, second));
        handler.unreachable.addAll(List.of("A:101:1", "A:101:2"));

        sync("A", 101, firstNode);
        sync("A", 102, secondNode);
        assertEquals(Integer.valueOf(1), first.getIsActive());
        assertTrue(handler.running.containsAll(List.of("A:102:1", "A:102:2")));
        assertEquals("connectionRefused", diagnostics.get("A:101:1").getReason());
        assertFalse(diagnostics.get("A:101:1").getReason().contains("secret"));
        assertNull(diagnostics.get("A:102:1"));

        handler.unreachable.remove("A:101:1");
        sync("A", 101, firstNode);
        assertNotNull(diagnostics.get("A:101:1").getRecoveredAt());
        assertNull(diagnostics.get("A:101:2").getRecoveredAt());
        assertEquals("reconnect", diagnostics.get("A:101:2").getStage());
    }

    /** 排除只停止对应租户，策略读失败时保有连接，移除排除后只启动激活订阅。 */
    @Test
    public void hotExclusionDoesNotAffectAnotherTenantWithSameSubscriptionId() {
        subscriptions.put("A", List.of(subscription(1L), subscription(2L)));
        subscriptions.put("B", List.of(subscription(1L)));

        sync("A", 101, firstNode);
        sync("B", 101, firstNode);
        exclusions.add("A:101");
        rejectPolicyRead = true;
        sync("A", 101, firstNode);
        assertTrue(handler.running.contains("A:101:1"));
        rejectPolicyRead = false;
        sync("A", 101, firstNode);
        assertEquals(Set.of("B:101:1"), handler.running);
        int createCount = handler.attemptCount;
        sync("A", 101, firstNode);
        assertEquals(createCount, handler.attemptCount);

        exclusions.clear();
        subscriptions.put("A", List.of(subscription(1L)));
        sync("A", 101, firstNode);
        assertEquals(Set.of("A:101:1", "B:101:1"), handler.running);
    }

    /** 临时诊断写失败时保留实际失败结果，数据库恢复后写回。 */
    @Test
    public void diagnosticWriteCanBeRetriedAfterConnectionRecovers() {
        subscriptions.put("A", List.of(subscription(1L)));
        handler.unreachable.add("A:101:1");
        rejectDiagnosticWrite = true;
        sync("A", 101, firstNode);
        assertTrue(diagnostics.isEmpty());

        rejectDiagnosticWrite = false;
        handler.unreachable.clear();
        sync("A", 101, firstNode);
        assertTrue(handler.running.contains("A:101:1"));
        assertNotNull(diagnostics.get("A:101:1").getRecoveredAt());
    }

    /** 装配生产管理器，仅替换数据库边界和消息队列。 */
    private SubscribeManager buildManager() throws Exception {
        MqSubscribeMapper subscribeMapper = (MqSubscribeMapper) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{MqSubscribeMapper.class}, (proxy, method, args) -> {
                    List<SubscribeVo> rows = subscriptions.getOrDefault(TenantContext.get().getTenantUuid(), List.of());
                    if ("listActiveSubscriptions".equals(method.getName())) {
                        return rows;
                    }
                    if ("lockSubscribeById".equals(method.getName())) {
                        return rows.stream().map(SubscribeVo::getId).filter(args[0]::equals).findFirst().orElse(null);
                    }
                    throw new AssertionError("同步流程不得写入订阅状态：" + method.getName());
                });
        MqSubscribeNodeMapper nodeMapper = (MqSubscribeNodeMapper) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{MqSubscribeNodeMapper.class}, (proxy, method, args) -> {
                    String tenant = TenantContext.get().getTenantUuid();
                    if ("getNodeExclusion".equals(method.getName())) {
                        if (rejectPolicyRead) {
                            throw new IllegalStateException("模拟策略读取失败");
                        }
                        if (exclusions.contains(tenant + ":" + args[0])) {
                            return 1;
                        }
                        return null;
                    }
                    SubscribeNodeDiagnosticVo diagnostic = (SubscribeNodeDiagnosticVo) args[0];
                    String key = tenant + ":" + diagnostic.getServerId() + ":" + diagnostic.getSubscribeId();
                    if ("upsertDiagnostic".equals(method.getName())) {
                        if (rejectDiagnosticWrite) {
                            throw new IllegalStateException("模拟诊断写入失败");
                        }
                        diagnostics.put(key, diagnostic);
                    } else if ("markRecovered".equals(method.getName()) && diagnostics.containsKey(key)) {
                        diagnostics.get(key).setRecoveredAt(diagnostic.getRecoveredAt());
                    }
                    return null;
                });
        SubscribeManager manager = new SubscribeManager();
        setField(manager, "mqSubscribeMapper", subscribeMapper);
        setField(manager, "mqSubscribeNodeMapper", nodeMapper);
        setField(manager, "transactionManager", new AbstractPlatformTransactionManager() {
            @Override
            protected Object doGetTransaction() {
                return new Object();
            }

            @Override
            protected void doBegin(Object transaction, TransactionDefinition definition) {
            }

            @Override
            protected void doCommit(DefaultTransactionStatus status) {
            }

            @Override
            protected void doRollback(DefaultTransactionStatus status) {
            }
        });
        return manager;
    }

    /** 测试以字段注入替身，无需为生产组件增加专用构造器。 */
    private void setField(SubscribeManager manager, String name, Object value) throws Exception {
        Field field = SubscribeManager.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(manager, value);
    }

    /** 模拟指定节点在指定租户下执行一个同步周期。 */
    private void sync(String tenant, int serverId, SubscribeManager manager) {
        Config.SCHEDULE_SERVER_ID = serverId;
        TenantContext.init(tenant);
        manager.synchronizeCurrentTenant();
    }

    /** 两个租户故意复用历史系统订阅 ID。 */
    private SubscribeVo subscription(long id) {
        SubscribeVo subscribe = new SubscribeVo();
        subscribe.setId(id);
        subscribe.setName("subscription-" + id);
        subscribe.setTopicName("test-topic");
        subscribe.setHandler(BROKER);
        subscribe.setIsActive(1);
        return subscribe;
    }

    private static class TestHandler implements IMqHandler {
        private final Set<String> unreachable = new HashSet<>();
        private final Set<String> running = new HashSet<>();
        private int attemptCount;

        @Override
        public String getName() {
            return BROKER;
        }

        @Override
        public String getLabel() {
            return BROKER;
        }

        @Override
        public boolean create(SubscribeVo subscribe) {
            attemptCount++;
            String key = key(subscribe);
            if (unreachable.contains(key)) {
                throw new IllegalStateException("Connection refused password=secret");
            }
            running.add(key);
            return true;
        }

        @Override
        public void reconnect(SubscribeVo subscribe) {
            create(subscribe);
        }

        @Override
        public boolean isRunning(SubscribeVo subscribe) {
            return running.contains(key(subscribe));
        }

        @Override
        public void destroy(SubscribeVo subscribe) {
            running.remove(key(subscribe));
        }

        @Override
        public void send(String topicName, String content) {
            throw new AssertionError("同步订阅不应发送消息");
        }

        @Override
        public boolean isEnable() {
            return true;
        }

        @Override
        public List<HealthcheckResultVo> healthCheck(SubscribeVo subscribe) {
            return List.of();
        }

        /** 两个模拟 JVM 的消费者独立，各自按当前租户定位。 */
        private String key(SubscribeVo subscribe) {
            return TenantContext.get().getTenantUuid() + ":" + Config.SCHEDULE_SERVER_ID + ":" + subscribe.getId();
        }
    }
}
