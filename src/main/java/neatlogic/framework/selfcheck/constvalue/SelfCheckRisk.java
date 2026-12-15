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

package neatlogic.framework.selfcheck.constvalue;

/** 自检 API 的数据变更风险。 */
public enum SelfCheckRisk {
    /** 只读检查，不产生需要清理的业务数据。 */
    READ_ONLY,
    /** 检查可能写入数据，执行后必须调用 API 自身的幂等清理逻辑。 */
    SELF_CLEANING,
    /** 产生无法回滚的外部影响，仅允许单次执行。 */
    EXTERNAL_EFFECT
}
