/*
 *
 * Copyright (C) 2025  TechSure Co., Ltd.  All Rights Reserved.
 * This file is part of the NeatLogic software.
 * Licensed under the NeatLogic Sustainable Use License (NSUL), Version 4.x – 2025.
 * You may use this file only in compliance with the License.
 * See the LICENSE file distributed with this work for the full license text.
 * Unless required by applicable law or agreed to in writing, software distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *
 */

package neatlogic.module.framework.mq.heartbreak.handler;

import neatlogic.framework.heartbeat.core.IHeartbreakHandler;
import neatlogic.framework.mq.core.SubscribeManager;
import org.springframework.stereotype.Service;

import javax.annotation.Resource;

@Service
public class SubscribeHeartbreakHandler implements IHeartbreakHandler {
    @Resource
    private SubscribeManager subscribeManager;

    /** 失联节点只触发当前节点重新核对资格及订阅状态。 */
    @Override
    public void whenServerInactivated(Integer serverId) {
        subscribeManager.synchronizeActiveTenants();
    }
}
