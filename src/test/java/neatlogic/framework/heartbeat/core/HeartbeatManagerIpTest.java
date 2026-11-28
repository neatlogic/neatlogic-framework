/*
 * Copyright (C) 2026 TechSure Co., Ltd. All Rights Reserved.
 */
package neatlogic.framework.heartbeat.core;

import neatlogic.framework.common.config.Config;
import neatlogic.framework.heartbeat.dao.mapper.ServerMapper;
import neatlogic.framework.heartbeat.dto.ServerClusterVo;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.IntFunction;

import static org.junit.Assert.*;

/** 使用本机 UDP 路由和只读 Mapper 验证注册 IP，不依赖外网、DNS 或数据库。 */
public class HeartbeatManagerIpTest {
    private static final String REGISTERED_IP = "127.0.0.1";
    private static final String INVALID_HOST = "[invalid]";
    private static final int REMOTE_PORT = 3306;
    private static final int PROBE_SERVER_ID = 874321;
    private static final String CONFLICTING_IP = "192.0.2.20";
    private static final String OLD_MULTIPLE_IPS = REGISTERED_IP + "," + CONFLICTING_IP;

    @Rule
    public final TemporaryFolder temporaryFolder = new TemporaryFolder();

    private final HeartbeatManager manager = new HeartbeatManager();
    private String originalDbHost;
    private Integer originalDbPort;
    private int originalCheckEnable;
    private ServerClusterVo storedServer;
    private int lookupCalls;

    /** 原配置仅保存在内存中，测试使用本机字面量地址和禁止写入的 Mapper。 */
    @Before
    public void setUp() throws Exception {
        originalDbHost = (String) configField("DB_HOST").get(null);
        originalDbPort = (Integer) configField("DB_PORT").get(null);
        originalCheckEnable = Config.SCHEDULE_SERVER_ID_CHECK_ENABLE();
        setDbEndpoint(REGISTERED_IP);
        setCheckEnable(1);
        setMapper(manager, serverId -> {
            assertEquals(Config.SCHEDULE_SERVER_ID, serverId);
            lookupCalls++;
            return storedServer;
        });
    }

    /** 无论断言是否成功均恢复配置，不输出或持久化原始值。 */
    @After
    public void tearDown() throws Exception {
        try {
            configField("DB_HOST").set(null, originalDbHost);
        } finally {
            try {
                configField("DB_PORT").set(null, originalDbPort);
            } finally {
                setCheckEnable(originalCheckEnable);
            }
        }
    }

    /** UDP connect 只选择本机路由，不发送数据，也不要求目标端口存在监听服务。 */
    @Test
    public void resolvesLocalAddressThroughLoopbackRoute() throws Exception {
        assertEquals(REGISTERED_IP, invokePrivate(manager, "getLocalIpByRemoteHost",
                new Class<?>[]{String.class, int.class}, REGISTERED_IP, REMOTE_PORT));
        assertEquals(0, lookupCalls);
    }

    /** 非法 IPv6 字面量在解析阶段直接失败，不发起 DNS 查询，并由生产方法返回空 IP。 */
    @Test
    public void invalidAddressLiteralReturnsEmptyIp() throws Exception {
        assertEquals("", invokePrivate(manager, "getLocalIpByRemoteHost",
                new Class<?>[]{String.class, int.class}, INVALID_HOST, REMOTE_PORT));
        assertEquals(0, lookupCalls);
    }

    /** 关闭校验仍获取真实路由地址，但不查询可能冲突的运行节点。 */
    @Test
    public void disabledCheckResolvesAddressWithoutLookingUpServer() throws Exception {
        setCheckEnable(0);
        storedServer = server(ServerClusterVo.STARTUP, CONFLICTING_IP);
        assertEquals(REGISTERED_IP, invokePrivate(manager, "getServerIp", new Class<?>[0]));
        assertEquals(0, lookupCalls);
    }

    /** 开启校验时，已有运行节点的 IP 与路由出口地址完全相同才匹配。 */
    @Test
    public void enabledCheckAcceptsIdenticalSingleAddress() throws Exception {
        storedServer = server(ServerClusterVo.STARTUP, REGISTERED_IP);
        assertEquals(REGISTERED_IP, invokePrivate(manager, "getServerIp", new Class<?>[0]));
        assertEquals(1, lookupCalls);
    }

    /** 首次注册、停机记录及空白旧 IP，在路由成功或返回空 IP 时都不会触发冲突。 */
    @Test
    public void permitsMissingStoppedAndBlankRecordsWithEitherRouteResult() throws Exception {
        for (String host : List.of(REGISTERED_IP, INVALID_HOST)) {
            setDbEndpoint(host);
            String expectedIp = REGISTERED_IP.equals(host) ? REGISTERED_IP : "";
            for (ServerClusterVo record : Arrays.asList(null, server(ServerClusterVo.STOP, CONFLICTING_IP),
                    server(ServerClusterVo.STARTUP, null), server(ServerClusterVo.STARTUP, " "))) {
                storedServer = record;
                assertEquals(expectedIp, invokePrivate(manager, "getServerIp", new Class<?>[0]));
            }
        }
        assertEquals(8, lookupCalls);
    }

    /** 校验关闭时，真实地址解析失败返回空 IP，且不会查询已有运行节点。 */
    @Test
    public void disabledCheckPermitsEmptyIpWithoutLookingUpServer() throws Exception {
        setDbEndpoint(INVALID_HOST);
        setCheckEnable(0);
        storedServer = server(ServerClusterVo.STARTUP, CONFLICTING_IP);
        assertEquals("", invokePrivate(manager, "getServerIp", new Class<?>[0]));
        assertEquals(0, lookupCalls);
    }

    /** 不同单 IP、包含当前地址的旧多 IP 和 localhost 文本都不等于实际路由地址。 */
    @Test
    public void exitsBeforeRegistrationForMismatchedRunningNodeAddresses() throws Exception {
        assertConflictExit("different", CONFLICTING_IP, REGISTERED_IP);
        assertConflictExit("multiple", OLD_MULTIPLE_IPS, REGISTERED_IP);
        assertConflictExit("localhost", "localhost", REGISTERED_IP);
    }

    /** 获取 IP 失败后仍校验已有运行节点的非空地址，不能以空结果绕过冲突检查。 */
    @Test
    public void emptyLocalIpStillConflictsWithRunningNodeAddress() throws Exception {
        assertConflictExit("empty", CONFLICTING_IP, "");
    }

    /** 独立 IPv4-only JVM 对 IPv6 回环地址连接失败，验证真实 SocketException 被捕获。 */
    @Test
    public void socketConnectionFailureReturnsEmptyIp() throws Exception {
        String output = runProbe("socketFailure", 0, "-Djava.net.preferIPv4Stack=true");
        assertTrue(output, output.contains("java.net.SocketException"));
        assertTrue(output, output.contains("SOCKET_FAILURE_RETURNED_EMPTY_IP"));
    }

    /** 在独立 JVM 调用真实 myInit，验证冲突时退出且没有执行节点或计数器写入。 */
    private void assertConflictExit(String scenario, String oldIp, String localIp) throws Exception {
        String output = runProbe(scenario, 1);
        assertTrue(output, output.contains("CHECKED_EXISTING_SERVER"));
        assertTrue(output, output.contains(String.valueOf(PROBE_SERVER_ID)) && output.contains("(" + oldIp + ")")
                && output.contains("(" + localIp + ")"));
    }

    /** 使用 JDK 参数文件避免 Windows 长类路径限制，各场景独立保存临时输出。 */
    private String runProbe(String scenario, int expectedExitCode, String... jvmOptions) throws Exception {
        Path argumentFile = temporaryFolder.newFile("java-" + scenario + ".args").toPath();
        Path outputFile = temporaryFolder.newFile("startup-" + scenario + ".log").toPath();
        String classPath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        List<String> arguments = new ArrayList<>();
        arguments.add("-Dfile.encoding=UTF-8");
        arguments.addAll(Arrays.asList(jvmOptions));
        arguments.add("-cp");
        arguments.add("\"" + classPath.replace("\\", "\\\\").replace("\"", "\\\"") + "\"");
        arguments.add(RouteProbe.class.getName());
        arguments.add(scenario);
        Files.write(argumentFile, arguments);
        Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "@" + argumentFile)
                .redirectErrorStream(true).redirectOutput(outputFile.toFile()).start();
        try {
            assertTrue("心跳路由子进程未在限时内退出", process.waitFor(30, TimeUnit.SECONDS));
            String output = Files.readString(outputFile);
            assertEquals(output, expectedExitCode, process.exitValue());
            assertFalse(output, output.contains("AssertionError") || output.contains("Exception in thread"));
            return output;
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                process.waitFor(5, TimeUnit.SECONDS);
            }
        }
    }

    /** 子进程覆盖真实路由失败或启动冲突，禁止通过替身跳过被测生产方法。 */
    public static final class RouteProbe {
        /** 冲突场景只允许查询一次旧节点；异常场景只有生产方法确实返回空 IP 才输出成功标记。 */
        public static void main(String[] args) throws Exception {
            HeartbeatManager manager = new HeartbeatManager();
            if ("socketFailure".equals(args[0])) {
                assertEquals("", invokePrivate(manager, "getLocalIpByRemoteHost",
                        new Class<?>[]{String.class, int.class}, "::1", REMOTE_PORT));
                System.out.println("SOCKET_FAILURE_RETURNED_EMPTY_IP");
                return;
            }
            Config.SCHEDULE_SERVER_ID = PROBE_SERVER_ID;
            setCheckEnable(1);
            setDbEndpoint("empty".equals(args[0]) ? INVALID_HOST : REGISTERED_IP);
            String oldIp = "multiple".equals(args[0]) ? OLD_MULTIPLE_IPS
                    : "localhost".equals(args[0]) ? "localhost" : CONFLICTING_IP;
            int[] lookupCalls = {0};
            setMapper(manager, serverId -> {
                assertEquals(PROBE_SERVER_ID, serverId);
                assertEquals(1, ++lookupCalls[0]);
                System.out.println("CHECKED_EXISTING_SERVER");
                return server(ServerClusterVo.STARTUP, oldIp);
            });
            manager.myInit();
            throw new AssertionError("Conflicting server ID allowed initialization to continue");
        }
    }

    /** 仅在测试内反射调用私有方法，解除反射包装以保留实际异常类型。 */
    private static String invokePrivate(HeartbeatManager target, String name, Class<?>[] parameterTypes, Object... args) throws Exception {
        Method method = HeartbeatManager.class.getDeclaredMethod(name, parameterTypes);
        method.setAccessible(true);
        try {
            return (String) method.invoke(target, args);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception) {
                throw (Exception) cause;
            }
            if (cause instanceof Error) {
                throw (Error) cause;
            }
            throw new AssertionError(cause);
        }
    }

    /** 访问配置字段以临时替换路由目标，生产配置文件保持不变。 */
    private static Field configField(String name) throws ReflectiveOperationException {
        Field field = Config.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    /** 设置仅用于测试的远端地址和合法端口，不建立数据库连接。 */
    private static void setDbEndpoint(String host) throws ReflectiveOperationException {
        configField("DB_HOST").set(null, host);
        configField("DB_PORT").set(null, REMOTE_PORT);
    }

    /** 临时切换重复服务器 ID 校验开关。 */
    private static void setCheckEnable(int value) throws ReflectiveOperationException {
        configField("SCHEDULE_SERVER_ID_CHECK_ENABLE").setInt(null, value);
    }

    /** 禁止任何未预期的 Mapper 调用，包括旧数据库地址查询及节点写入。 */
    private static void setMapper(HeartbeatManager manager, IntFunction<ServerClusterVo> lookup) throws ReflectiveOperationException {
        ServerMapper mapper = (ServerMapper) Proxy.newProxyInstance(ServerMapper.class.getClassLoader(),
                new Class<?>[]{ServerMapper.class}, (proxy, method, args) -> {
                    if (method.getName().equals("getServerLockByServerId")) {
                        return lookup.apply((Integer) args[0]);
                    }
                    throw new AssertionError("Unexpected database operation: " + method.getName());
                });
        Field field = HeartbeatManager.class.getDeclaredField("serverMapper");
        field.setAccessible(true);
        field.set(manager, mapper);
    }

    /** 只构造注册校验所需的旧节点状态和 IP。 */
    private static ServerClusterVo server(String status, String ip) {
        ServerClusterVo server = new ServerClusterVo();
        server.setStatus(status);
        server.setIp(ip);
        return server;
    }
}
