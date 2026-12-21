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

import java.util.List;

/** 可针对不同输入重复执行的布尔表达式，已组合的表达式可作为上层分组的节点。 */
@FunctionalInterface
public interface BooleanExpression<T> {
    /** 判断当前输入是否满足条件，执行异常由调用方处理。 */
    boolean evaluate(T data);

    /** 按与优先于或的规则组合相邻节点，单节点允许省略连接符列表。 */
    static <T> BooleanExpression<T> combine(List<BooleanExpression<T>> nodes, List<String> joins) {
        if (nodes == null || nodes.isEmpty()) {
            throw new IllegalArgumentException("表达式节点不能为空");
        }
        if (joins == null) {
            joins = List.of();
        }
        if (joins.size() != nodes.size() - 1) {
            throw new IllegalArgumentException("表达式节点与连接符数量不匹配");
        }
        List<BooleanExpression<T>> terms = List.copyOf(nodes);
        if (terms.size() == 1) {
            return terms.get(0);
        }
        // 以或为分界记录每段连续与条件的结束位置，执行时无需递归或重新解析连接符。
        int[] ends = new int[terms.size()];
        int segment = 0;
        int position = 0;
        for (String join : joins) {
            position++;
            if ("or".equals(join)) {
                ends[segment++] = position;
            } else if (!"and".equals(join)) {
                throw new IllegalArgumentException("不支持的逻辑连接符：" + join);
            }
        }
        ends[segment] = terms.size();
        return data -> {
            int start = 0;
            int group = 0;
            while (start < terms.size()) {
                int end = ends[group++];
                int index = start;
                while (index < end && terms.get(index).evaluate(data)) {
                    index++;
                }
                if (index == end) {
                    return true;
                }
                start = end;
            }
            return false;
        };
    }
}
