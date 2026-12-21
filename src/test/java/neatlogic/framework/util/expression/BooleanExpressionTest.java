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

import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/** 通过真值和实际调用顺序验证逻辑组合与短路。 */
public class BooleanExpressionTest {
    /** 穷举四个输入的真值，同时验证同一表达式反复执行不会保留上次结果。 */
    @Test
    public void verifyPrecedenceAndGrouping() {
        BooleanExpression<Integer> a = mask -> (mask & 1) != 0;
        BooleanExpression<Integer> b = mask -> (mask & 2) != 0;
        BooleanExpression<Integer> c = mask -> (mask & 4) != 0;
        BooleanExpression<Integer> d = mask -> (mask & 8) != 0;
        BooleanExpression<Integer> flat = BooleanExpression.combine(List.of(a, b, c, d), List.of("or", "and", "or"));
        BooleanExpression<Integer> left = BooleanExpression.combine(List.of(a, b), List.of("or"));
        BooleanExpression<Integer> right = BooleanExpression.combine(List.of(c, d), List.of("or"));
        BooleanExpression<Integer> grouped = BooleanExpression.combine(List.of(left, right), List.of("and"));
        for (int i = 0; i < 16; i++) {
            Assert.assertEquals(a.evaluate(i) || b.evaluate(i) && c.evaluate(i) || d.evaluate(i), flat.evaluate(i));
            Assert.assertEquals((a.evaluate(i) || b.evaluate(i)) && (c.evaluate(i) || d.evaluate(i)), grouped.evaluate(i));
        }
    }

    /** 左侧与条件失败后应跳过第二项，后续或条件命中后应停止执行。 */
    @Test
    public void verifyShortCircuit() {
        List<Integer> calls = new ArrayList<>();
        BooleanExpression<Integer> expression = BooleanExpression.combine(List.of(
                i -> calls.add(1) && i > 0, i -> calls.add(2), i -> calls.add(3), i -> calls.add(4)),
                List.of("and", "or", "or"));
        Assert.assertTrue(expression.evaluate(0));
        Assert.assertEquals(List.of(1, 3), calls);
        calls.clear();
        Assert.assertTrue(expression.evaluate(1));
        Assert.assertEquals(List.of(1, 2), calls);
    }

    /** 单条件允许无连接符。 */
    @Test
    public void verifySingleNode() {
        BooleanExpression<Integer> single = i -> i > 0;
        Assert.assertSame(single, BooleanExpression.combine(List.of(single), null));
    }

    /** 遇到意外的运算符应拒绝执行。 */
    @Test(expected = IllegalArgumentException.class)
    public void rejectUnknownJoin() {
        BooleanExpression.combine(List.of(i -> true, i -> true), List.of("xor"));
    }

    /** 连接符缺失时禁止悄悄忽略条件。 */
    @Test(expected = IllegalArgumentException.class)
    public void rejectMissingJoin() {
        BooleanExpression.combine(List.of(i -> true, i -> true), List.of());
    }

    /** 解析全部处理器和旧版带连字符的名称。 */
    @Test
    public void verifyHandlers() {
        for (String name : List.of("between", "equal", "gt", "gte", "in-work-time", "is-not-null", "is-null",
                "like", "lt", "lte", "not-equal", "not-like", "out-work-time")) {
            Assert.assertNotNull(ExpressionHandler.resolve(name));
        }
    }

    /** 未注册名称不得参与计算。 */
    @Test(expected = IllegalArgumentException.class)
    public void rejectUnknownHandler() {
        ExpressionHandler.resolve("unknown");
    }
}
