/*
 * Copyright (C) 2025  TechSure Co., Ltd.  All Rights Reserved.
 * This file is part of the NeatLogic software.
 * Licensed under the NeatLogic Sustainable Use License (NSUL), Version 4.x – 2025.
 * You may use this file only in compliance with the License.
 * See the LICENSE file distributed with this work for the full license text.
 * Unless required by applicable law or agreed to in writing, software distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 */

package neatlogic.framework.restful.dto;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import neatlogic.framework.restful.core.privateapi.PrivateApiComponentFactory;
import neatlogic.framework.restful.enums.ApiType;
import org.junit.Test;

import java.lang.reflect.Field;
import java.util.Collections;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/** 验证 API 管理页收到的接口归属与调用、帮助地址。 */
public class ApiVoPublicInterfaceTest {
    private static final String TOKEN = "suzhoubank/processtask/unified/handle";
    private static final String PRIVATE_HANDLER = ApiVoPublicInterfaceTest.class.getName() + ".PrivateHandler";

    /** 公开处理器不在私有注册表中，返回给前端的归属必须是布尔值 false。 */
    @Test
    public void serializesPublicInterfaceWithPublicRoutes() {
        ApiVo api = objectApi(ApiVoPublicInterfaceTest.class.getName() + ".PublicHandler");

        JSONObject row = JSON.parseObject(JSON.toJSONString(api));

        assertEquals(Boolean.FALSE, row.get("isPrivate"));
        assertEquals("public/api/rest/" + TOKEN, row.getString("url"));
        assertEquals("public/api/help/rest/" + TOKEN, row.getString("helpUrl"));
    }

    /** 私有注册处理器继续生成内部路由，测试只清理自己的注册项。 */
    @Test
    public void serializesRegisteredPrivateInterfaceWithInternalRoutes() {
        ApiHandlerVo handler = new ApiHandlerVo();
        handler.setHandler(PRIVATE_HANDLER);
        handler.setPrivate(true);
        Map<String, ApiHandlerVo> handlers = PrivateApiComponentFactory.getApiHandlerMap();
        assertNull(handlers.putIfAbsent(PRIVATE_HANDLER, handler));
        try {
            JSONObject row = JSON.parseObject(JSON.toJSONString(objectApi(PRIVATE_HANDLER)));

            assertEquals(Boolean.TRUE, row.get("isPrivate"));
            assertEquals("api/rest/" + TOKEN, row.getString("url"));
            assertEquals("api/help/rest/" + TOKEN, row.getString("helpUrl"));
        } finally {
            handlers.remove(PRIVATE_HANDLER, handler);
        }
    }

    /** 已有的显式归属优先于未命中私有注册表时使用的默认值。 */
    @Test
    public void explicitPrivacyTakesPrecedenceOverHandlerLookup() {
        ApiVo api = objectApi(ApiVoPublicInterfaceTest.class.getName() + ".UnregisteredHandler");
        api.setIsPrivate(true);

        assertEquals(Boolean.TRUE, api.getIsPrivate());
        assertEquals("api/rest/" + TOKEN, api.getUrl());
        assertEquals("api/help/rest/" + TOKEN, api.getHelpUrl());
    }

    /** 缺少处理器的旧数据保持归属未定，两个地址也留空。 */
    @Test
    public void missingHandlerLeavesPrivacyAndRoutesUnset() {
        ApiVo api = objectApi(null);

        assertNull(api.getIsPrivate());
        assertNull(api.getUrl());
        assertNull(api.getHelpUrl());
    }

    /** 预设的调用地址和帮助地址优先于根据接口元数据生成的地址。 */
    @Test
    public void preservesPresetRoutes() throws ReflectiveOperationException {
        ApiVo api = objectApi(ApiVoPublicInterfaceTest.class.getName() + ".PublicHandler");
        api.setUrl("public/api/rest/preset");
        // 帮助地址没有公开 setter，通过字段注入模拟已经填充的值。
        Field helpUrl = ApiVo.class.getDeclaredField("helpUrl");
        helpUrl.setAccessible(true);
        helpUrl.set(api, "public/api/help/rest/preset");

        assertEquals("public/api/rest/preset", api.getUrl());
        assertEquals("public/api/help/rest/preset", api.getHelpUrl());
    }

    /** 构造能生成路由的最小元数据，序列化时无需加载认证方式翻译。 */
    private ApiVo objectApi(String handler) {
        ApiVo api = new ApiVo();
        api.setHandler(handler);
        api.setToken(TOKEN);
        api.setType(ApiType.OBJECT.getValue());
        api.setAuthTypeList(Collections.emptyList());
        return api;
    }
}
