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
        assertEquals("64KB", Config.AUDIT_FILE_MAX_SIZE());
    }

    /** 移除配置后恢复默认的文件数量和统一的文件大小。 */
    @Test
    public void restoresDefaultsAfterRemoval() {
        properties.setProperty("audit.file.max.count", "1");
        properties.setProperty("audit.file.max.size", "50MB");
        Config.loadAuditFileConfig(properties);
        assertEquals(1, Config.AUDIT_FILE_MAX_COUNT());
        assertEquals("50MB", Config.AUDIT_FILE_MAX_SIZE());
        Config.loadAuditFileConfig(new Properties());
        assertEquals(100, Config.AUDIT_FILE_MAX_COUNT());
        assertEquals("30mb", Config.AUDIT_FILE_MAX_SIZE());
    }

    /** 空值、非正数及格式错误的配置均回退到默认值。 */
    @Test
    public void ignoresInvalidLimits() {
        for (String invalid : new String[]{"", " ", "0", "0MB", "-1", "invalid"}) {
            properties.setProperty("audit.file.max.count", invalid);
            properties.setProperty("audit.file.max.size", invalid);
            Config.loadAuditFileConfig(properties);
            assertEquals(100, Config.AUDIT_FILE_MAX_COUNT());
            assertEquals("30mb", Config.AUDIT_FILE_MAX_SIZE());
        }
    }

    /** 小于或等于1GB时，保留不同单位的原始写法。 */
    @Test
    public void keepsSizesUpToOneGigabyte() {
        for (String size : new String[]{"64KB", "30mb", "500MB", "1073741823", "1073741824", "1048576KB", "1024MB", "1GB"}) {
            properties.setProperty("audit.file.max.size", size);
            Config.loadAuditFileConfig(properties);
            assertEquals(size, Config.AUDIT_FILE_MAX_SIZE());
        }
    }

    /** 超限时按1gb生效，不改变文件数量和配置源中的原值。 */
    @Test
    public void capsOversizedValuesAcrossUnits() {
        properties.setProperty("audit.file.max.count", "200");
        for (String size : new String[]{"1073741825", "1048577KB", "1025MB", "2GB", "5GB"}) {
            properties.setProperty("audit.file.max.size", size);
            Config.loadAuditFileConfig(properties);
            assertEquals(size, "1gb", Config.AUDIT_FILE_MAX_SIZE());
            assertEquals(200, Config.AUDIT_FILE_MAX_COUNT());
            assertEquals(size, properties.getProperty("audit.file.max.size"));
        }
    }

    /** 覆盖单位换算溢出为零、小正数以及数字本身超过long范围的情况。 */
    @Test
    public void preventsOverflowBeforeUnitConversion() {
        for (String size : new String[]{"17179869184GB", "17592186044417MB", "9223372036854775808", "99999999999999999999KB"}) {
            properties.setProperty("audit.file.max.size", size);
            Config.loadAuditFileConfig(properties);
            assertEquals(size, "1gb", Config.AUDIT_FILE_MAX_SIZE());
        }
        // 数值超大也不能跳过单位校验。
        properties.setProperty("audit.file.max.size", "99999999999999999999TB");
        Config.loadAuditFileConfig(properties);
        assertEquals("30mb", Config.AUDIT_FILE_MAX_SIZE());
    }

    /** 模拟动态发布、调小和删除配置，确认上限不会影响后续更新。 */
    @Test
    public void reappliesLimitOnReload() {
        properties.setProperty("audit.file.max.size", "500MB");
        Config.loadAuditFileConfig(properties);
        assertEquals("500MB", Config.AUDIT_FILE_MAX_SIZE());
        properties.setProperty("audit.file.max.size", "3GB");
        Config.loadAuditFileConfig(properties);
        assertEquals("1gb", Config.AUDIT_FILE_MAX_SIZE());
        properties.setProperty("audit.file.max.size", "50MB");
        Config.loadAuditFileConfig(properties);
        assertEquals("50MB", Config.AUDIT_FILE_MAX_SIZE());
        properties.remove("audit.file.max.size");
        Config.loadAuditFileConfig(properties);
        assertEquals("30mb", Config.AUDIT_FILE_MAX_SIZE());
    }
}
