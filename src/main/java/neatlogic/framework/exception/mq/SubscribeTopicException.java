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

package neatlogic.framework.exception.mq;

import neatlogic.framework.exception.core.ApiException;

public class SubscribeTopicException extends ApiException {
    public SubscribeTopicException(String topicName, String clientName, String error) {
        super("{0}订阅主题：{1}失败，异常：{2}", clientName, topicName, error);
    }

    /** 保留连接异常的原始类型，供节点诊断提取脱敏摘要。 */
    public SubscribeTopicException(String topicName, String clientName, Exception cause) {
        this(topicName, clientName, cause.getMessage());
        initCause(cause);
    }
}
