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

package neatlogic.framework.mq.core;

import neatlogic.framework.asynchronization.threadlocal.TenantContext;
import neatlogic.framework.mq.dao.mapper.MqSubscribeMapper;
import neatlogic.framework.mq.dto.SubscribeVo;
import org.springframework.beans.factory.annotation.Autowired;

import javax.annotation.Resource;
import java.util.Objects;

public abstract class SubscribeHandlerBase implements ISubscribeHandler {
    protected static MqSubscribeMapper mqSubscribeMapper;

    @Resource
    private SubscribeManager subscribeManager;

    @Autowired
    public void setMqSubscribeMapper(MqSubscribeMapper _mqSubscribeMapper) {
        mqSubscribeMapper = _mqSubscribeMapper;
    }

    @Override
    public final void onMessage(SubscribeVo subscribeVo, Object message) {
        //由于这是通过MQ监听触发的线程，因此需要自己初始化TenantContext
        TenantContext.init();
        TenantContext.get().switchTenant(subscribeVo.getTenantUuid());
        //从DB再查一次订阅信息，检查订阅是否仍然有效
        SubscribeVo checkSubscribeVo = mqSubscribeMapper.getSubscribeByName(subscribeVo.getName());
        // 消费线程只检查业务状态，连接的停止由订阅管理器协调，避免消费者等待自身退出。
        if (checkSubscribeVo != null && Objects.equals(checkSubscribeVo.getIsActive(), 1)) {
            myOnMessage(checkSubscribeVo, message);
        } else {
            subscribeManager.scheduleCurrentTenantSync();
        }
    }

    protected abstract void myOnMessage(SubscribeVo subscribeVo, Object message);
}
