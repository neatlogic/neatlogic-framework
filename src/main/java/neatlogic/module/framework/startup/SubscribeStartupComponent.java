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

package neatlogic.module.framework.startup;

import neatlogic.framework.asynchronization.thread.NeatLogicThread;
import neatlogic.framework.common.config.Config;
import neatlogic.framework.mq.core.SubscribeHandlerFactory;
import neatlogic.framework.mq.core.SubscribeManager;
import neatlogic.framework.mq.dao.mapper.MqSubscribeMapper;
import neatlogic.framework.mq.dto.SubscribeVo;
import neatlogic.framework.startup.StartupBase;
import org.springframework.stereotype.Service;

import javax.annotation.PreDestroy;
import javax.annotation.Resource;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

@Service
public class SubscribeStartupComponent extends StartupBase {
    @Resource
    private MqSubscribeMapper mqSubscribeMapper;

    @Resource
    private SubscribeManager subscribeManager;

    private ScheduledExecutorService scheduler;

    @Override
    public String getName() {
        return "订阅消息队列主题";
    }

    /** 先注册系统订阅定义，再按当前租户的节点策略创建消费者。 */
    @Override
    public int executeForCurrentTenant() {
        for (SubscribeVo definition : SubscribeHandlerFactory.getSystemSubscribeList()) {
            SubscribeVo subscribe = new SubscribeVo();
            subscribe.setName(definition.getName());
            subscribe.setTopicName(definition.getTopicName());
            subscribe.setClassName(definition.getClassName());
            subscribe.setDescription(definition.getStoredDescription());
            subscribe.setIsDurable(definition.getIsDurable());
            subscribe.setIsActive(definition.getIsActive());
            subscribe.setConfigStr(definition.getConfigStr());
            subscribe.setServerId(definition.getServerId());
            subscribe.setHandler(definition.getHandler());
            mqSubscribeMapper.syncSystemSubscribe(subscribe);
        }
        subscribeManager.synchronizeCurrentTenant();
        return 0;
    }

    /** 在原重连周期中读取租户期望状态，也处理其他节点提交的变更。 */
    @Override
    public int executeForAllTenant() {
        scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "MQ-SUBSCRIBE-SYNC");
            thread.setDaemon(true);
            return thread;
        });
        Runnable synchronize = new NeatLogicThread("MQ-SUBSCRIBE-SYNC") {
            @Override
            protected void execute() {
                subscribeManager.synchronizeActiveTenants();
            }
        };
        int period = Config.MQ_SUBSCRIBE_RECONNECT_PERIOD();
        scheduler.scheduleWithFixedDelay(synchronize, period, period, TimeUnit.SECONDS);
        return 0;
    }

    /** 模块关闭时释放定时任务。 */
    @PreDestroy
    public void stop() {
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
    }

    @Override
    public int sort() {
        return 0;
    }
}
