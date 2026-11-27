/*
 * Copyright (C) 2026 TechSure Co., Ltd. All Rights Reserved.
 */
package neatlogic.framework.heartbeat.core;

import neatlogic.framework.common.config.Config;
import neatlogic.framework.heartbeat.dao.mapper.ServerMapper;
import neatlogic.framework.heartbeat.dto.ServerClusterVo;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.net.SocketException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.*;

/** 验证多网卡注册、历史 IP 兼容，以及采集失败时节点数据不会被修改。 */
public class HeartbeatManagerIpTest {
    private final TestHeartbeatManager manager = new TestHeartbeatManager();
    private Field checkEnableField;
    private int originalCheckEnable;
    private ServerClusterVo storedServer;
    private String userFunctionValue;
    private int mapperCalls;
    private int legacyLookupCalls;

    /** 使用只读 Mapper 替身，任意意外的数据库写入都会立即使测试失败。 */
    @Before
    public void setUp() throws Exception {
        checkEnableField = Config.class.getDeclaredField("SCHEDULE_SERVER_ID_CHECK_ENABLE");
        checkEnableField.setAccessible(true);
        originalCheckEnable = checkEnableField.getInt(null);
        checkEnableField.setInt(null, 1);
        ServerMapper mapper = (ServerMapper) Proxy.newProxyInstance(ServerMapper.class.getClassLoader(),
                new Class<?>[]{ServerMapper.class}, (proxy, method, args) -> {
                    mapperCalls++;
                    if (method.getName().equals("getServerLockByServerId")) {
                        return storedServer;
                    }
                    if (method.getName().equals("getUserFunctionValue")) {
                        legacyLookupCalls++;
                        return userFunctionValue;
                    }
                    throw new AssertionError("Unexpected database operation: " + method.getName());
                });
        Field mapperField = HeartbeatManager.class.getDeclaredField("serverMapper");
        mapperField.setAccessible(true);
        mapperField.set(manager, mapper);
    }

    /** 恢复配置静态值，避免影响同一 JVM 内的其他测试。 */
    @After
    public void tearDown() throws Exception {
        checkEnableField.setInt(null, originalCheckEnable);
    }

    /** 所有地址均被保存，去重和排序后仍可超过历史列长，不能静默截断。 */
    @Test
    public void collectsAllAddressesInStableOrderWithoutTruncation() {
        manager.addresses = Arrays.asList("192.168.100.106", "192.168.100.101", "192.168.100.105",
                "192.168.100.103", "192.168.100.102", "192.168.100.104", "192.168.100.101");
        String result = manager.getServerIp();
        assertEquals("192.168.100.101,192.168.100.102,192.168.100.103,192.168.100.104,192.168.100.105,192.168.100.106", result);
        assertTrue(result.length() > 50);
        assertEquals(0, legacyLookupCalls);
    }

    /** 多网卡增减或顺序变化仍可通过完整地址交集识别，旧单 IP 也按同一规则识别。 */
    @Test
    public void acceptsOldSingleAddressAndOverlappingAddressLists() {
        for (String oldIp : Arrays.asList("192.168.1.8", "192.168.1.8,10.1.1.1", " 10.1.1.1 , 192.168.1.8 , ")) {
            storedServer = server(ServerClusterVo.STARTUP, oldIp);
            assertEquals("10.0.0.12,192.168.1.8", manager.getServerIp());
        }
        assertEquals(0, legacyLookupCalls);
    }

    /** 新多 IP 记录没有交集时不得使用数据库可见地址绕过校验。 */
    @Test
    public void rejectsDisjointAddressListsWithoutLegacyLookup() {
        userFunctionValue = "root@172.16.0.1";
        assertFalse(manager.isSameServerIp("172.16.0.1,172.16.0.2", Set.of("10.0.0.12", "192.168.1.8")));
        assertEquals(0, mapperCalls);
    }

    /** 地址校验不使用子串，避免把 10.0.0.1 误认成 10.0.0.10。 */
    @Test
    public void rejectsPartialAddressMatches() {
        assertFalse(manager.isSameServerIp("10.0.0.1", Set.of("10.0.0.10")));
        assertEquals(1, legacyLookupCalls);
    }

    /** 历史 localhost 和 127.0.0.1 可互相识别，注册值仍只使用本机网卡地址。 */
    @Test
    public void migratesLegacyLoopbackAliasesToLocalAddressList() {
        for (String[] pair : new String[][]{{"localhost", "root@127.0.0.1"}, {"127.0.0.1", "root@localhost"}}) {
            storedServer = server(ServerClusterVo.STARTUP, pair[0]);
            userFunctionValue = pair[1];
            assertEquals("10.0.0.12,192.168.1.8", manager.getServerIp());
        }
        assertEquals(2, legacyLookupCalls);
    }

    /** 历史 NAT 地址和主机名单值可按原 USER() 结果识别，兼容没有 @ 的结果。 */
    @Test
    public void migratesLegacyDatabaseVisibleAddressAndHostname() {
        for (String[] pair : new String[][]{{"203.0.113.7", "root@203.0.113.7"}, {"app-host", "root@app-host"}, {"app-host", "app-host"}}) {
            storedServer = server(ServerClusterVo.STARTUP, pair[0]);
            userFunctionValue = pair[1];
            assertEquals("10.0.0.12,192.168.1.8", manager.getServerIp());
        }
        assertEquals(3, legacyLookupCalls);
    }

    /** 旧单值与本机及 USER() 均不一致时应拒绝，空 USER() 也不能放行。 */
    @Test
    public void rejectsUnrelatedOrEmptyLegacyAddress() {
        for (String value : Arrays.asList("root@172.16.0.2", "", null)) {
            userFunctionValue = value;
            assertFalse(manager.isSameServerIp("172.16.0.1", Set.of("10.0.0.12")));
        }
        assertEquals(3, legacyLookupCalls);
    }

    /** 首次注册、已停机节点及历史空 IP 不需要进行数据库旧值兜底。 */
    @Test
    public void allowsMissingStoppedAndBlankIpRecords() {
        for (ServerClusterVo record : Arrays.asList(null, server(ServerClusterVo.STOP, "172.16.0.1"),
                server(ServerClusterVo.STARTUP, null), server(ServerClusterVo.STARTUP, " "))) {
            storedServer = record;
            assertEquals("10.0.0.12,192.168.1.8", manager.getServerIp());
        }
        assertEquals(0, legacyLookupCalls);
    }

    /** 关闭校验时仍保留历史空 IP 行为，且完全不采集网卡、不查询旧 IP。 */
    @Test
    public void disabledCheckDoesNotCollectOrQueryAddresses() throws Exception {
        checkEnableField.setInt(null, 0);
        manager.failure = new SocketException("Enumeration must not run");
        assertEquals("", manager.getServerIp());
        assertEquals(0, manager.collectionCalls);
        assertEquals(0, mapperCalls);
    }

    /** 空地址必须在重置节点和注册之前失败，不允许查询 USER() 代替本机地址。 */
    @Test
    public void emptyLocalAddressesFailBeforeAnyDatabaseOperation() {
        manager.addresses = Collections.emptyList();
        try {
            manager.myInit();
            fail("Empty local IPv4 addresses must reject startup");
        } catch (IllegalStateException expected) {
            assertNotNull(expected.getMessage());
            assertNull(expected.getCause());
        }
        assertEquals(1, manager.collectionCalls);
        assertEquals(0, mapperCalls);
    }

    /** 网卡枚举异常保留根因，并在任何数据库操作、定时心跳启动之前终止初始化。 */
    @Test
    public void socketFailureRetainsCauseAndDoesNotTouchDatabase() {
        manager.failure = new SocketException("Network enumeration failed");
        try {
            manager.myInit();
            fail("SocketException must reject startup");
        } catch (IllegalStateException expected) {
            assertSame(manager.failure, expected.getCause());
        }
        assertEquals(1, manager.collectionCalls);
        assertEquals(0, mapperCalls);
    }

    /** 创建历史节点输入，只提供本次校验关注的状态和 IP。 */
    private ServerClusterVo server(String status, String ip) {
        ServerClusterVo server = new ServerClusterVo();
        server.setStatus(status);
        server.setIp(ip);
        return server;
    }

    /** 用固定网卡结果代替操作系统枚举，测试不依赖执行机器的真实网络配置。 */
    private static final class TestHeartbeatManager extends HeartbeatManager {
        private List<String> addresses = Arrays.asList("192.168.1.8", "10.0.0.12");
        private SocketException failure;
        private int collectionCalls;

        /** 可模拟空列表和枚举失败，确保异常发生在完整 myInit 调用链的采集步骤。 */
        @Override
        List<String> getLocalIpv4Addresses() throws SocketException {
            collectionCalls++;
            if (failure != null) {
                throw failure;
            }
            return addresses;
        }
    }
}
