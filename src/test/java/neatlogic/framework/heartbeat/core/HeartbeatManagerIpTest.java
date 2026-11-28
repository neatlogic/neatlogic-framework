/*
 * Copyright (C) 2026 TechSure Co., Ltd. All Rights Reserved.
 */
package neatlogic.framework.heartbeat.core;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import neatlogic.framework.common.config.Config;
import neatlogic.framework.heartbeat.dao.mapper.ServerMapper;
import neatlogic.framework.heartbeat.dto.ServerClusterVo;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.IntFunction;

import static org.junit.Assert.*;

/** 使用合成 JDBC URL、本机 UDP 路由和只读 Mapper 验证注册 IP，不依赖外网、外部 DNS 或数据库。 */
public class HeartbeatManagerIpTest {
    private static final String REGISTERED_IP = "127.0.0.1";
    private static final String INVALID_HOST = "[::invalid]";
    private static final int REMOTE_PORT = 3306;
    private static final int PROBE_SERVER_ID = 874321;
    private static final String CONFLICTING_IP = "192.0.2.20";
    private static final String OLD_MULTIPLE_IPS = REGISTERED_IP + "," + CONFLICTING_IP;
    private static final String IPV6_JDBC_URL = "jdbc:mysql://[::1]:3306/heartbeat_test";
    private static final String INVALID_JDBC_URL = "jdbc:mysql://127.0.0.1:invalid/heartbeat_test";

    @Rule
    public final TemporaryFolder temporaryFolder = new TemporaryFolder();

    private final HeartbeatManager manager = new HeartbeatManager();
    private String originalDbUrl;
    private String originalDbHost;
    private Integer originalDbPort;
    private int originalCheckEnable;
    private ServerClusterVo storedServer;
    private int lookupCalls;

    /** 原配置仅保存在内存中，测试使用本机字面量地址和禁止写入的 Mapper。 */
    @Before
    public void setUp() throws Exception {
        originalDbUrl = (String) configField("DB_URL").get(null);
        originalDbHost = (String) configField("DB_HOST").get(null);
        originalDbPort = (Integer) configField("DB_PORT").get(null);
        originalCheckEnable = Config.SCHEDULE_SERVER_ID_CHECK_ENABLE();
        // 旧字段固定为安全回环目标；若错误回退，非法 URL 用例会得到非空 IP 并失败。
        configField("DB_HOST").set(null, REGISTERED_IP);
        configField("DB_PORT").set(null, REMOTE_PORT);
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
            configField("DB_URL").set(null, originalDbUrl);
        } finally {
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
    }

    /** 普通 URL 的显式端口、默认端口、查询参数及主机专属参数都应指向正确路由。 */
    @Test
    public void resolvesSupportedSingleHostJdbcUrlForms() throws Exception {
        setCheckEnable(0);
        for (String url : List.of(
                "jdbc:mysql://127.0.0.1:13306/heartbeat_test",
                "jdbc:mysql://127.0.0.1/heartbeat_test",
                "jdbc:mysql://127.0.0.1:13306/heartbeat_test?useSSL=false&serverTimezone=Asia%2FShanghai",
                "jdbc:mysql://address=(host=127.0.0.1)(port=13306)/heartbeat_test")) {
            setJdbcUrl(url);
            assertEquals(REGISTERED_IP, invokePrivate(manager, "getServerIp", new Class<?>[0]));
        }
        // 缺省主机遵循驱动的 localhost 规则，预期地址由本机同一目标路由独立获得。
        String localhostIp = invokePrivate(manager, "getLocalIpByRemoteHost",
                new Class<?>[]{String.class, int.class}, "localhost", REMOTE_PORT);
        assertFalse(localhostIp.isEmpty());
        setJdbcUrl("jdbc:mysql:///heartbeat_test");
        assertEquals(localhostIp, invokePrivate(manager, "getServerIp", new Class<?>[0]));
        assertEquals(0, lookupCalls);
    }

    /** 三种多主机类型固定取首项 IPv4 回环，后续 IPv6 回环不得被当作实际目标。 */
    @Test
    public void supportedMultipleHostUrlsUseFirstHost() throws Exception {
        setCheckEnable(0);
        for (String prefix : List.of("jdbc:mysql://", "jdbc:mysql:loadbalance://", "jdbc:mysql:replication://")) {
            setJdbcUrl(prefix + "127.0.0.1:13306,[::1]:3306/heartbeat_test");
            assertEquals(REGISTERED_IP, invokePrivate(manager, "getServerIp", new Class<?>[0]));
        }
        assertEquals(0, lookupCalls);
    }

    /** 空、非法、非支持协议或越界端口均使用空 IP，禁止回退到旧 host/port 配置。 */
    @Test
    public void invalidOrUnsupportedJdbcUrlsReturnEmptyIp() throws Exception {
        setCheckEnable(0);
        for (String url : Arrays.asList(null, "", " ", "invalid-url", INVALID_JDBC_URL,
                "jdbc:mysql://127.0.0.1:0/heartbeat_test",
                "jdbc:mysql://127.0.0.1:65536/heartbeat_test",
                "jdbc:mysql://127.0.0.1:2147483648/heartbeat_test",
                "jdbc:mysql+srv://127.0.0.1/heartbeat_test",
                "mysqlx://127.0.0.1:33060/heartbeat_test",
                "jdbc:postgresql://127.0.0.1:5432/heartbeat_test")) {
            setJdbcUrl(url);
            assertEquals("", invokePrivate(manager, "getServerIp", new Class<?>[0]));
        }
        assertEquals(0, lookupCalls);
    }

    /** JDBC URL 有效时，旧字段即使不可解析或端口非法也不能影响注册 IP。 */
    @Test
    public void jdbcUrlTakesPrecedenceOverLegacyHostAndPort() throws Exception {
        setCheckEnable(0);
        configField("DB_HOST").set(null, INVALID_HOST);
        configField("DB_PORT").set(null, -1);
        assertEquals(REGISTERED_IP, invokePrivate(manager, "getServerIp", new Class<?>[0]));
        assertEquals(0, lookupCalls);
    }

    /** IPv6 回环支持由独立 JDK 调用确认，不能因被测 URL 解析失败而跳过测试。 */
    @Test
    public void resolvesBracketedIpv6JdbcUrlWhenLoopbackIsAvailable() throws Exception {
        String expectedIp;
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.connect(new InetSocketAddress(InetAddress.getByName("::1"), REMOTE_PORT));
            expectedIp = socket.getLocalAddress().getHostAddress();
        } catch (IOException e) {
            Assume.assumeNoException("当前环境不支持 IPv6 回环路由", e);
            return;
        }
        setCheckEnable(0);
        setJdbcUrl(IPV6_JDBC_URL);
        assertEquals(expectedIp, invokePrivate(manager, "getServerIp", new Class<?>[0]));
        assertEquals(0, lookupCalls);
    }

    /** 仅用合成敏感参数检查控制台及应用日志，成功和解析失败都不能泄露 URL。 */
    @Test
    public void doesNotLogJdbcUrlOrSensitiveParameterValues() throws Exception {
        String marker = "heartbeat-synthetic-secret-marker";
        String validUrl = "jdbc:mysql://127.0.0.1:13306/heartbeat_test?user=synthetic_user&password=" + marker;
        // 未知 JDBC 协议的驱动异常原文包含完整 URL，可检出误记录异常消息导致的敏感参数泄露。
        String invalidUrl = "jdbc:unsupported://127.0.0.1:13306/heartbeat_test?user=synthetic_user&password=" + marker;
        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;
        ByteArrayOutputStream console = new ByteArrayOutputStream();
        Logger logger = (Logger) LoggerFactory.getLogger(HeartbeatManager.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try (PrintStream captured = new PrintStream(console, true, StandardCharsets.UTF_8)) {
            System.setOut(captured);
            System.setErr(captured);
            setCheckEnable(0);
            setJdbcUrl(validUrl);
            assertEquals(REGISTERED_IP, invokePrivate(manager, "getServerIp", new Class<?>[0]));
            setJdbcUrl(invalidUrl);
            assertEquals("", invokePrivate(manager, "getServerIp", new Class<?>[0]));
        } finally {
            System.setOut(originalOut);
            System.setErr(originalErr);
            logger.detachAppender(appender);
            appender.stop();
        }
        StringBuilder output = new StringBuilder(console.toString(StandardCharsets.UTF_8));
        for (ILoggingEvent event : appender.list) {
            output.append(event.getFormattedMessage());
            if (event.getThrowableProxy() != null) {
                output.append(ThrowableProxyUtil.asString(event.getThrowableProxy()));
            }
        }
        assertFalse(output.toString().contains(validUrl));
        assertFalse(output.toString().contains(invalidUrl));
        assertFalse(output.toString().contains(marker));
        assertFalse(output.toString().contains("synthetic_user"));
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

    /** 地址解析或 JDBC URL 解析失败后仍校验运行节点，不能以空 IP 绕过冲突检查。 */
    @Test
    public void emptyLocalIpStillConflictsWithRunningNodeAddress() throws Exception {
        assertConflictExit("empty", CONFLICTING_IP, "");
        assertConflictExit("invalidUrl", CONFLICTING_IP, "");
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
                // 从完整 IPv6 JDBC URL 进入注册入口，验证真实路由异常被捕获且未绕过 URL 解析。
                setJdbcUrl(IPV6_JDBC_URL);
                setCheckEnable(0);
                assertEquals("", invokePrivate(manager, "getServerIp", new Class<?>[0]));
                System.out.println("SOCKET_FAILURE_RETURNED_EMPTY_IP");
                return;
            }
            Config.SCHEDULE_SERVER_ID = PROBE_SERVER_ID;
            setCheckEnable(1);
            setDbEndpoint("empty".equals(args[0]) ? INVALID_HOST : REGISTERED_IP);
            if ("invalidUrl".equals(args[0])) {
                setJdbcUrl(INVALID_JDBC_URL);
            }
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

    /** 将仅用于测试的地址写入合成 JDBC URL，不触碰旧 host/port 字段或建立数据库连接。 */
    private static void setDbEndpoint(String host) throws ReflectiveOperationException {
        setJdbcUrl("jdbc:mysql://" + host + ":" + REMOTE_PORT + "/heartbeat_test");
    }

    /** URL 只使用测试字面量，原值由外层生命周期在内存中保存和恢复。 */
    private static void setJdbcUrl(String url) throws ReflectiveOperationException {
        configField("DB_URL").set(null, url);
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
