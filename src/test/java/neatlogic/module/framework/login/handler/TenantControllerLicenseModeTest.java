package neatlogic.module.framework.login.handler;

import com.alibaba.fastjson.JSON;
import neatlogic.framework.asynchronization.threadlocal.TenantContext;
import neatlogic.framework.common.config.Config;
import neatlogic.framework.common.util.TenantUtil;
import neatlogic.framework.config.ConfigManager;
import neatlogic.framework.dao.mapper.ConfigMapper;
import neatlogic.framework.dao.mapper.ThemeMapper;
import org.junit.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Proxy;
import java.util.Set;

import static org.junit.Assert.assertEquals;

public class TenantControllerLicenseModeTest {
    /** 无证或无效证书时，租户初始化仍能正常返回，即使部署保留旧的全局校验开关。 */
    @Test
    public void initializesTenantWithMissingOrInvalidLicense() throws Exception {
        String tenant = "test-runtime-license-mode";
        Object previousFlag = ReflectionTestUtils.getField(Config.class, "ENABLE_VALID_LICENSE");
        Object previousLicense = ReflectionTestUtils.getField(Config.class, "LICENSE");
        Object previousMapper = ReflectionTestUtils.getField(ConfigManager.class, "configMapper");
        TenantController controller = new TenantController();
        ReflectionTestUtils.setField(controller, "themeMapper", defaultMapper(ThemeMapper.class));
        ReflectionTestUtils.setField(controller, "isLoad", true);
        TenantUtil.addTenant(tenant);
        try {
            ReflectionTestUtils.setField(Config.class, "ENABLE_VALID_LICENSE", true);
            ReflectionTestUtils.setField(ConfigManager.class, "configMapper", defaultMapper(ConfigMapper.class));
            for (String license : new String[]{null, "invalid#certificate"}) {
                ReflectionTestUtils.setField(Config.class, "LICENSE", license);
                var response = new MockHttpServletResponse();
                controller.checkTenant(tenant, new MockHttpServletRequest(), response);
                assertEquals(200, response.getStatus());
                assertEquals("OK", JSON.parseObject(response.getContentAsString()).getString("Status"));
            }
        } finally {
            ReflectionTestUtils.setField(Config.class, "ENABLE_VALID_LICENSE", previousFlag);
            ReflectionTestUtils.setField(Config.class, "LICENSE", previousLicense);
            ReflectionTestUtils.setField(ConfigManager.class, "configMapper", previousMapper);
            TenantContext.get().release();
            ((Set<?>) ReflectionTestUtils.getField(TenantUtil.class, "tenantSet")).remove(tenant);
        }
    }

    /** 模拟无租户自定义设置时的 Mapper 返回值。 */
    private static <T> T defaultMapper(Class<T> type) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> null));
    }
}
