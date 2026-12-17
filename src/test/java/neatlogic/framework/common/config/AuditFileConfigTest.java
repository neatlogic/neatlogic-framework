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

    /** 数量支持超过原窗口上限，文件大小保留带单位的配置字符串。 */
    @Test
    public void usesConfiguredLimits() {
        properties.setProperty("audit.file.max.count", "200");
        properties.setProperty("audit.file.max.size", "64KB");
        Config.loadAuditFileConfig(properties);
        assertEquals(200, Config.AUDIT_FILE_MAX_COUNT());
        assertEquals("64KB", Config.AUDIT_FILE_MAX_SIZE("30mb"));
    }

    /** 移除配置后恢复原数量，并按审计类型分别取默认大小。 */
    @Test
    public void restoresDefaultsAfterRemoval() {
        properties.setProperty("audit.file.max.count", "1");
        properties.setProperty("audit.file.max.size", "50MB");
        Config.loadAuditFileConfig(properties);
        assertEquals(1, Config.AUDIT_FILE_MAX_COUNT());
        assertEquals("50MB", Config.AUDIT_FILE_MAX_SIZE("30mb"));
        Config.loadAuditFileConfig(new Properties());
        assertEquals(100, Config.AUDIT_FILE_MAX_COUNT());
        assertEquals("30mb", Config.AUDIT_FILE_MAX_SIZE("30mb"));
        assertEquals("10MB", Config.AUDIT_FILE_MAX_SIZE("10MB"));
    }

    /** 空值、非正数及格式错误的配置均回退到默认值。 */
    @Test
    public void ignoresInvalidLimits() {
        for (String invalid : new String[]{"", " ", "0", "0MB", "-1", "invalid"}) {
            properties.setProperty("audit.file.max.count", invalid);
            properties.setProperty("audit.file.max.size", invalid);
            Config.loadAuditFileConfig(properties);
            assertEquals(100, Config.AUDIT_FILE_MAX_COUNT());
            assertEquals("30mb", Config.AUDIT_FILE_MAX_SIZE("30mb"));
        }
    }
}
