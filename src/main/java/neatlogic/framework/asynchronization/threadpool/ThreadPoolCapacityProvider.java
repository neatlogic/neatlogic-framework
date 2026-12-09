/*
 * Copyright (C) 2025 TechSure Co., Ltd. All Rights Reserved.
 * This file is part of the NeatLogic software.
 * Licensed under the NeatLogic Sustainable Use License (NSUL), Version 4.x – 2025.
 * See the LICENSE file distributed with this work for the full license text.
 */

package neatlogic.framework.asynchronization.threadpool;

import java.util.Properties;
import java.util.function.Supplier;

/** 为线程池提供可选的容量策略。 */
public interface ThreadPoolCapacityProvider {
    /** 根据当前配置生成容量策略，返回空策略或空额度时使用基础容量。 */
    Supplier<Capacity> loadCapacity(Properties configuration);

    /** 共享线程池的总线程上限。 */
    record Capacity(int maxWorkers) {
        public Capacity {
            if (maxWorkers <= 0) {
                throw new IllegalArgumentException("线程池容量必须大于零");
            }
        }
    }
}
