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

package neatlogic.framework.util.expression;

import com.alibaba.fastjson.JSONArray;
import neatlogic.framework.util.javascript.expressionHandler.*;

/** 复用既有条件处理器的 Java 调用入口。 */
@FunctionalInterface
public interface ExpressionHandler {
    /** 用条件值判断输入值，保留处理器既有的标签和条件标识参数。 */
    boolean calculate(JSONArray data, JSONArray condition, String label, String uuid);

    /** 构建规则时去除旧运算符名称中的连字符，只允许调用已注册的处理器。 */
    static ExpressionHandler resolve(String expression) {
        if (expression == null) {
            throw new IllegalArgumentException("条件运算符不能为空");
        }
        switch (expression.replace("-", "")) {
            case "between":
                return between::calculate;
            case "equal":
                return equal::calculate;
            case "gt":
                return gt::calculate;
            case "gte":
                return gte::calculate;
            case "inworktime":
                return inworktime::calculate;
            case "isnotnull":
                return isnotnull::calculate;
            case "isnull":
                return isnull::calculate;
            case "like":
                return like::calculate;
            case "lt":
                return lt::calculate;
            case "lte":
                return lte::calculate;
            case "notequal":
                return notequal::calculate;
            case "notlike":
                return notlike::calculate;
            case "outworktime":
                return outworktime::calculate;
            default:
                throw new IllegalArgumentException("不支持的条件运算符：" + expression);
        }
    }
}
