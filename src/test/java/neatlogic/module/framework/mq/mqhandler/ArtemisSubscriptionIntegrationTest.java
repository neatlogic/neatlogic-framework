package neatlogic.module.framework.mq.mqhandler;

import neatlogic.framework.asynchronization.threadlocal.TenantContext;
import neatlogic.framework.common.config.Config;
import neatlogic.framework.mq.core.IMqHandler;
import neatlogic.framework.mq.core.ISubscribeHandler;
import neatlogic.framework.mq.core.SubscribeHandlerFactory;
import neatlogic.framework.mq.dto.SubscribeVo;
import org.junit.Assume;
import org.junit.Test;

import javax.jms.TextMessage;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

/** 使用显式指定的隔离代理验证 Artemis 消费生命周期。 */
public class ArtemisSubscriptionIntegrationTest {
    /** 同 ID 的两个租户保持独立，停止和重连不影响可用租户及发送路径。 */
    @Test
    @SuppressWarnings("unchecked")
    public void queueAndTopicResumeAfterLocalConsumerStops() throws Exception {
        String url = System.getProperty("artemis.integration.url");
        Assume.assumeTrue("未配置真实 Artemis 测试代理", url != null && !url.isBlank());

        Field registry = SubscribeHandlerFactory.class.getDeclaredField("componentMap");
        registry.setAccessible(true);
        Map<String, ISubscribeHandler> handlers = (Map<String, ISubscribeHandler>) registry.get(null);
        BlockingQueue<String> received = new LinkedBlockingQueue<>();
        ISubscribeHandler listener = new ISubscribeHandler() {
            @Override
            public String getName() {
                return "artemis-subscription-test";
            }

            @Override
            public String getLabel() {
                return getName();
            }

            @Override
            public void onMessage(SubscribeVo subscribeVo, Object message) {
                try {
                    received.add(subscribeVo.getTenantUuid() + ":" + ((TextMessage) message).getText());
                } catch (Exception ex) {
                    throw new IllegalStateException(ex);
                }
            }
        };
        String[] fields = {"JMS_URL", "JMS_USER", "JMS_PASSWORD"};
        String[] overrides = {url, null, null};
        String[] previous = new String[fields.length];
        for (int index = 0; index < fields.length; index++) {
            previous[index] = replaceConfig(fields[index], overrides[index]);
        }
        handlers.put(listener.getClassName(), listener);
        String tenantA = "mqtest" + UUID.randomUUID().toString().replace("-", "");
        String tenantB = tenantA + "b";
        try {
            for (IMqHandler handler : List.of(new ActiveMqArtemisHandler(), new ActiveMqArtemisTopicHandler())) {
                SubscribeVo first = subscription(listener, handler.getName());
                SubscribeVo second = subscription(listener, handler.getName());
                try {
                    TenantContext.init(tenantA);
                    handler.create(first);
                    TenantContext.init(tenantB);
                    handler.create(second);
                    assertTrue(handler.isRunning(second));
                    TenantContext.init(tenantA);
                    assertTrue(handler.isRunning(first));
                    handler.destroy(first);
                    assertFalse(handler.isRunning(first));
                    TenantContext.init(tenantB);
                    assertTrue(handler.isRunning(second));
                    handler.send(second.getTopicName(), "still-running");
                    assertEquals(tenantB + ":still-running", received.poll(10, TimeUnit.SECONDS));

                    TenantContext.init(tenantA);
                    handler.reconnect(first);
                    handler.send(first.getTopicName(), "resumed");
                    assertEquals(tenantA + ":resumed", received.poll(10, TimeUnit.SECONDS));
                } finally {
                    TenantContext.init(tenantA);
                    handler.destroy(first);
                    TenantContext.init(tenantB);
                    handler.destroy(second);
                }
            }
        } finally {
            handlers.remove(listener.getClassName());
            for (int index = 0; index < fields.length; index++) {
                replaceConfig(fields[index], previous[index]);
            }
            TenantContext.get().release();
        }
    }

    /** 构造两个租户共用 ID 的订阅记录。 */
    private SubscribeVo subscription(ISubscribeHandler listener, String name) {
        SubscribeVo subscribe = new SubscribeVo();
        subscribe.setId(1L);
        subscribe.setClassName(listener.getClassName());
        subscribe.setName(name);
        subscribe.setTopicName(name);
        subscribe.setIsDurable(0);
        return subscribe;
    }

    /** 临时切换本用例的代理地址并返回原值。 */
    private String replaceConfig(String name, String value) throws Exception {
        Field field = Config.class.getDeclaredField(name);
        field.setAccessible(true);
        String previous = (String) field.get(null);
        field.set(null, value);
        return previous;
    }
}
