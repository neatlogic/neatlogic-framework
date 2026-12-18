package neatlogic.framework.file.core.appender;

import ch.qos.logback.core.util.FileSize;
import com.alibaba.fastjson.JSONObject;
import neatlogic.framework.asynchronization.threadlocal.TenantContext;
import neatlogic.framework.common.config.Config;
import neatlogic.framework.file.core.AuditType;
import neatlogic.framework.file.core.Event;
import neatlogic.framework.file.core.IEvent;
import neatlogic.framework.file.core.encoder.PatternLayoutEncoder;
import neatlogic.framework.file.core.rolling.FixedWindowRollingPolicy;
import neatlogic.framework.file.core.rolling.SizeBasedTriggeringPolicy;
import neatlogic.framework.file.core.util.InvocationGate;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.concurrent.*;

import static org.junit.Assert.*;

/** 通过配置加载入口模拟 Nacos 推送，验证各个 Appender 在轮转时独立更新配置。 */
public class AuditFileRefreshTest {
    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private final ConcurrentMap<String, Appender<IEvent>> cache = new ConcurrentHashMap<>();
    private Object previousCache;
    private Object previousHome;
    private final int previousCount = Config.AUDIT_FILE_MAX_COUNT();
    private final String previousSize = Config.AUDIT_FILE_MAX_SIZE();

    /** 隔离静态缓存和日志目录，避免影响其他测试或应用的写入器。 */
    @Before
    public void setUp() {
        previousCache = ReflectionTestUtils.getField(AppenderManager.class, "appenderCache");
        previousHome = ReflectionTestUtils.getField(Config.class, "AUDIT_HOME");
        ReflectionTestUtils.setField(AppenderManager.class, "appenderCache", cache);
        ReflectionTestUtils.setField(Config.class, "AUDIT_HOME", folder.getRoot().getAbsolutePath());
        reload(100, "30mb");
    }

    /** 关闭测试文件并恢复全局配置。 */
    @After
    public void tearDown() {
        cache.values().forEach(Appender::stop);
        ReflectionTestUtils.setField(Config.class, "AUDIT_FILE_MAX_COUNT", previousCount);
        ReflectionTestUtils.setField(Config.class, "AUDIT_FILE_MAX_SIZE", previousSize);
        ReflectionTestUtils.setField(Config.class, "AUDIT_HOME", previousHome);
        ReflectionTestUtils.setField(AppenderManager.class, "appenderCache", previousCache);
        TenantContext.get().release();
    }

    /** 模拟完整的配置内容，包含一个与审计日志无关的配置项。 */
    private void reload(int count, String size) {
        Properties prop = new Properties();
        prop.setProperty("audit.file.max.count", String.valueOf(count));
        prop.setProperty("audit.file.max.size", size);
        prop.setProperty("other", String.valueOf(System.nanoTime()));
        ReflectionTestUtils.invokeMethod(Config.class, "loadAuditFileConfig", prop);
    }

    /** 直接打开编号文件，保留生产环境的大小检查、编号计算和写入逻辑，无需符号链接权限。 */
    private static class NumberedAppender extends RollingFileAppender<IEvent> {
        private int index;
        private int rotations;

        NumberedAppender(File file, int index) throws IOException {
            setFile(file.getAbsolutePath());
            // 测试环境直接打开编号文件，避免依赖操作系统的符号链接权限。
            FixedWindowRollingPolicy window = new FixedWindowRollingPolicy() {
                @Override
                public int rollover(int currentIndex) {
                    // 复用生产代码的滚动文件编号计算及覆盖逻辑。
                    int nextIndex = super.rollover(currentIndex);
                    try {
                        openIndex(nextIndex);
                        rotations++;
                    } catch (IOException e) {
                        throw new AssertionError(e);
                    }
                    // 测试中已完成文件切换，跳过后续创建符号链接的操作。
                    return -1;
                }
            };
            window.setParent(this);
            window.setMaxIndex(Config.AUDIT_FILE_MAX_COUNT());
            window.start();
            setRollingPolicy(window);
            SizeBasedTriggeringPolicy<IEvent> size = new SizeBasedTriggeringPolicy<>();
            size.setMaxFileSize(FileSize.valueOf(Config.AUDIT_FILE_MAX_SIZE()));
            // 每条消息都检查文件大小，避免测试结果受检查间隔影响。
            ReflectionTestUtils.setField(size, "invocationGate", (InvocationGate) now -> false);
            size.start();
            setTriggeringPolicy(size);
            // 排除带时间戳的文件头尾，使大小边界只由测试消息的字节数决定。
            PatternLayoutEncoder encoder = new PatternLayoutEncoder() {
                @Override
                public byte[] headerBytes() {
                    return null;
                }

                @Override
                public byte[] footerBytes() {
                    return null;
                }
            };
            encoder.start();
            setEncoder(encoder);
            openIndex(index);
            started = true;
        }

        private void openIndex(int index) throws IOException {
            this.index = index;
            currentlyActiveFile = new File(getFile() + "." + index);
            openFile(currentlyActiveFile.getAbsolutePath());
        }
    }

    /** 按真实缓存键放入不同租户和类型的测试实例。 */
    private NumberedAppender cached(String tenant, AuditType type, int index) throws IOException {
        String key = tenant + "_" + type.getType();
        NumberedAppender appender = new NumberedAppender(new File(folder.getRoot(), key), index);
        cache.put(key, appender);
        return appender;
    }

    /** 使用正常审计事件，验证首条日志实际写入的目标文件。 */
    private void write(Appender<IEvent> appender, String message) {
        Event event = new Event("test", 0L, new JSONObject(), e -> {}, e -> {}, AuditType.API_AUDIT);
        event.setMessage(message);
        appender.doAppend(event);
        assertNotNull(event.getData().get("path"));
    }

    /** 验证写入器当前实际使用的编号上限和单文件字节数。 */
    private void assertLimits(RollingFileAppender<?> appender, int count, long bytes) {
        assertEquals(count, appender.getRollingPolicy().getMaxIndex());
        SizeBasedTriggeringPolicy<?> policy = (SizeBasedTriggeringPolicy<?>) appender.getTriggeringPolicy();
        assertEquals(bytes, policy.getMaxFileSize().getSize());
    }

    /** 调小两个限制后仍写满当前文件，轮转时按新数量回绕，后续文件按新大小滚动。 */
    @Test
    public void keepsOldThresholdUntilRollover() throws Exception {
        reload(100, "6");
        NumberedAppender appender = cached("a", AuditType.API_AUDIT, 80);
        write(appender, "1234");
        Path original = appender.currentlyActiveFile.toPath();
        OutputStream stream = appender.getOutputStream();
        reload(50, "2");
        TenantContext.init("a");
        assertSame(appender, AppenderManager.getAppender(AuditType.API_AUDIT));
        write(appender, "56");
        assertSame(stream, appender.getOutputStream());
        assertLimits(appender, 100, 6);
        assertEquals(0, appender.rotations);

        write(appender, "ab");
        assertLimits(appender, 50, 2);
        assertEquals(1, appender.index);
        assertEquals("123456", Files.readString(original));
        assertEquals("ab", Files.readString(appender.currentlyActiveFile.toPath()));
        write(appender, "c");
        assertEquals(2, appender.index);
        assertEquals(2, appender.rotations);
        assertEquals("c", Files.readString(appender.currentlyActiveFile.toPath()));
    }

    /** 当前文件按旧阈值轮转，多次发布后只采用最新配置，放大窗口允许写入编号 101。 */
    @Test
    public void usesLatestLimitsWhenGrowingWindow() throws Exception {
        reload(100, "4");
        NumberedAppender appender = cached("a", AuditType.API_AUDIT, 100);
        write(appender, "12");
        reload(50, "1");
        reload(200, "8");
        write(appender, "34");
        assertLimits(appender, 100, 4);
        write(appender, "abcd");
        assertEquals(101, appender.index);
        assertLimits(appender, 200, 8);
        reload(200, "8");
        write(appender, "efgh");
        assertEquals(1, appender.rotations);
        assertEquals("abcdefgh", Files.readString(appender.currentlyActiveFile.toPath()));
        write(appender, "i");
        assertEquals(102, appender.index);
    }

    /** 不同租户和类型的缓存实例各自轮转，未轮转的实例保留原配置。 */
    @Test
    public void rollsEachCachedAppenderIndependently() throws Exception {
        reload(100, "4KB");
        NumberedAppender api = cached("a", AuditType.API_AUDIT, 30);
        NumberedAppender integration = cached("a", AuditType.INTEGRATION_AUDIT, 50);
        NumberedAppender other = cached("b", AuditType.API_AUDIT, 80);
        reload(50, "4KB");
        api.rollover();
        assertEquals(31, api.index);
        assertLimits(api, 50, 4096);
        assertLimits(integration, 100, 4096);
        assertLimits(other, 100, 4096);
        reload(50, "2KB");
        integration.rollover();
        assertEquals(1, integration.index);
        assertLimits(integration, 50, 2048);
        assertLimits(api, 50, 4096);
        assertLimits(other, 100, 4096);
        other.rollover();
        assertEquals(1, other.index);
        assertLimits(other, 50, 2048);
    }

    /** 删除或错误配置在轮转时恢复默认值，动态窗口上限和启动时一致。 */
    @Test
    public void restoresDefaultsAndValidatesWindowAtRollover() throws Exception {
        reload(2, "1KB");
        NumberedAppender appender = cached("a", AuditType.API_AUDIT, 1);
        ReflectionTestUtils.invokeMethod(Config.class, "loadAuditFileConfig", new Properties());
        assertLimits(appender, 2, 1024);
        appender.rollover();
        assertLimits(appender, 100, 30L * 1024 * 1024);
        reload(Integer.MAX_VALUE, "1MB");
        NumberedAppender created = cached("b", AuditType.API_AUDIT, 1);
        int limit = created.getRollingPolicy().getMaxIndex();
        assertTrue(limit < Integer.MAX_VALUE);
        appender.rollover();
        assertLimits(appender, limit, 1024 * 1024);
        reload(-1, "invalid");
        assertLimits(appender, limit, 1024 * 1024);
        appender.rollover();
        assertLimits(appender, 100, 30L * 1024 * 1024);
    }

    /** 每轮让配置发布和文件轮转并发执行，取到的数量和大小必须来自同一次发布。 */
    @Test
    public void rollsWithConsistentConfigDuringReload() throws Exception {
        reload(100, "100KB");
        NumberedAppender appender = cached("a", AuditType.API_AUDIT, 1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        CyclicBarrier barrier = new CyclicBarrier(2);
        try {
            Future<?> publisher = pool.submit(() -> {
                for (int count = 101; count <= 140; count++) {
                    barrier.await(5, TimeUnit.SECONDS);
                    reload(count, count + "KB");
                }
                return null;
            });
            for (int count = 101; count <= 140; count++) {
                barrier.await(5, TimeUnit.SECONDS);
                appender.rollover();
                int actual = appender.getRollingPolicy().getMaxIndex();
                assertTrue(actual == count - 1 || actual == count);
                assertLimits(appender, actual, actual * 1024L);
            }
            publisher.get(5, TimeUnit.SECONDS);
            appender.rollover();
            assertLimits(appender, 140, 140 * 1024L);
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    /** 有符号链接权限时验证真实 Builder、缓存复用和文件切换。 */
    @Test
    public void rollsRealAuditFilesWithLatestConfig() throws Exception {
        Path root = folder.getRoot().toPath();
        try {
            Files.createSymbolicLink(root.resolve("link"), folder.newFile("target").toPath());
        } catch (IOException | UnsupportedOperationException e) {
            Assume.assumeNoException("当前环境无法创建日志符号链接", e);
        }
        TenantContext.init("audit");
        reload(100, "1KB");
        RollingFileAppender<IEvent> appender = (RollingFileAppender<IEvent>) AppenderManager.getAppender(AuditType.API_AUDIT);
        ReflectionTestUtils.setField(appender.getTriggeringPolicy(), "invocationGate", (InvocationGate) now -> false);
        Path active = Path.of(appender.getFile());
        Path first = Files.readSymbolicLink(active);
        write(appender, "first");
        reload(2, "1");
        assertSame(appender, AppenderManager.getAppender(AuditType.API_AUDIT));
        write(appender, "x".repeat(1024));
        assertEquals(first, Files.readSymbolicLink(active));
        write(appender, "second");
        Path second = Files.readSymbolicLink(active);
        assertEquals(Path.of(active + ".2"), second);
        assertLimits(appender, 2, 1);
        assertTrue(Files.readString(second).endsWith("second"));
        reload(1, "30mb");
        write(appender, "third");
        assertEquals(first, Files.readSymbolicLink(active));
        assertLimits(appender, 1, 30L * 1024 * 1024);
        assertTrue(Files.readString(first).endsWith("third"));
        assertTrue(Files.readString(second).contains("second"));
    }
}
