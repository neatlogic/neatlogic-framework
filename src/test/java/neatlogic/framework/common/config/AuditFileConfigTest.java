package neatlogic.framework.common.config;

import org.junit.After;
import org.junit.Test;

import java.util.Properties;

import static org.junit.Assert.assertEquals;

/** 验证审计日志滚动配置及原有默认值。 */
public class AuditFileConfigTest {
    private final Properties properties = new Properties();

    /** 恢复框架当前配置，避免影响其他用例。 */
    @After
    public void restoreConfig() {
        Config.loadAuditFileConfig(Config.getProperties());
    }

    /** 数量支持超过原窗口上限，文件大小支持带单位的配置。 */
    @Test
    public void usesConfiguredLimits() {
        properties.setProperty("audit.file.max.count", "200");
        properties.setProperty("audit.file.max.size", "64KB");
        Config.loadAuditFileConfig(properties);
        assertEquals(200, Config.AUDIT_FILE_MAX_COUNT());
        assertEquals(64 * 1024, Config.AUDIT_FILE_MAX_SIZE("30mb").getSize());
    }

    /** 移除配置后恢复原数量，并按审计类型分别取默认大小。 */
    @Test
    public void restoresDefaultsAfterRemoval() {
        properties.setProperty("audit.file.max.count", "1");
        properties.setProperty("audit.file.max.size", "50MB");
        Config.loadAuditFileConfig(properties);
        assertEquals(1, Config.AUDIT_FILE_MAX_COUNT());
        Config.loadAuditFileConfig(new Properties());
        assertEquals(100, Config.AUDIT_FILE_MAX_COUNT());
        assertEquals(30 * 1024 * 1024, Config.AUDIT_FILE_MAX_SIZE("30mb").getSize());
        assertEquals(10 * 1024 * 1024, Config.AUDIT_FILE_MAX_SIZE("10MB").getSize());
    }

    /** 非正数及格式错误的配置不影响日志写入。 */
    @Test
    public void ignoresInvalidLimits() {
        for (String invalid : new String[]{"0", "-1", "invalid", " "}) {
            properties.setProperty("audit.file.max.count", invalid);
            properties.setProperty("audit.file.max.size", invalid);
            Config.loadAuditFileConfig(properties);
            assertEquals(100, Config.AUDIT_FILE_MAX_COUNT());
            assertEquals(30 * 1024 * 1024, Config.AUDIT_FILE_MAX_SIZE("30mb").getSize());
        }
    }
}
