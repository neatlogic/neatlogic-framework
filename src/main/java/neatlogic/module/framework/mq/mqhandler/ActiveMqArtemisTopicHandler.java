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

package neatlogic.module.framework.mq.mqhandler;

import neatlogic.framework.asynchronization.threadlocal.TenantContext;
import neatlogic.framework.common.config.Config;
import neatlogic.framework.exception.mq.MqSendUnconfirmedException;
import neatlogic.framework.exception.mq.SubscribeHandlerNotFoundException;
import neatlogic.framework.exception.mq.SubscribeTopicException;
import neatlogic.framework.mq.core.IMqHandler;
import neatlogic.framework.mq.core.ISubscribeHandler;
import neatlogic.framework.mq.core.SubscribeHandlerFactory;
import neatlogic.framework.mq.core.SubscribeManager;
import neatlogic.framework.mq.dto.HealthcheckResultVo;
import neatlogic.framework.mq.dto.MqSendResultVo;
import neatlogic.framework.mq.dto.SubscribeVo;
import org.apache.activemq.artemis.api.core.ActiveMQException;
import org.apache.activemq.artemis.api.core.ActiveMQExceptionType;
import org.apache.activemq.artemis.api.core.ActiveMQInterruptedException;
import org.apache.activemq.artemis.jms.client.ActiveMQConnectionFactory;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jms.support.JmsUtils;
import org.springframework.stereotype.Component;

import javax.jms.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class ActiveMqArtemisTopicHandler implements IMqHandler {
    private static final Logger logger = LoggerFactory.getLogger(ActiveMqArtemisTopicHandler.class);
    private static final Map<String, ArtemisTopicConsumerHolder> consumerMap = new ConcurrentHashMap<>();
    private static final Map<String, Object> consumerLockMap = new ConcurrentHashMap<>();

    @Override
    public String getName() {
        return "artemis-topic";
    }

    @Override
    public String getLabel() {
        return "ActiveMQ Artemis Topic";
    }

    @Override
    public boolean create(SubscribeVo subVo) throws SubscribeTopicException {
        String consumerKey = SubscribeManager.localConsumerKey(subVo);
        Object lock = consumerLockMap.computeIfAbsent(consumerKey, id -> new Object());
        synchronized (lock) {
            if (consumerMap.containsKey(consumerKey)) {
                return true;
            }
            ISubscribeHandler subscribeHandler = SubscribeHandlerFactory.getHandler(subVo.getClassName());
            if (subscribeHandler == null) {
                throw new SubscribeHandlerNotFoundException(subVo.getClassName());
            }
            String tenantUuid = TenantContext.get().getTenantUuid();
            String topicName = subVo.getTopicName();
            String destinationName = buildTopicName(tenantUuid, topicName);
            ActiveMQConnectionFactory connectionFactory = null;
            Connection connection = null;
            Session session = null;
            MessageConsumer consumer = null;
            try {
                connectionFactory = createConnectionFactory();
                connection = connectionFactory.createConnection();
                connection.start();
                session = connection.createSession(false, Session.AUTO_ACKNOWLEDGE);
                Topic topic = session.createTopic(destinationName);
                String subscriptionName = buildSubscriptionName(tenantUuid, subVo);
                boolean durable = isDurable(subVo);
                consumer = createConsumer(session, topic, subscriptionName, durable);
                subVo.setTenantUuid(tenantUuid);
                consumer.setMessageListener(message -> {
                    try {
                        subscribeHandler.onMessage(subVo, message);
                    } catch (Exception ex) {
                        logger.error("消费 Artemis Topic 消息失败，消息将被丢弃，destination={}, subscriptionName={}, 异常：{}",
                                destinationName, subscriptionName, ex.getMessage(), ex);
                    }
                });
                consumerMap.put(consumerKey, new ArtemisTopicConsumerHolder(connectionFactory, connection, session, consumer));
                logger.info("Artemis Topic 订阅启动成功，destination={}, subscriptionName={}, durable={}",
                        destinationName, subscriptionName, durable);
                return true;
            } catch (Exception ex) {
                JmsUtils.closeMessageConsumer(consumer);
                JmsUtils.closeSession(session);
                JmsUtils.closeConnection(connection);
                closeConnectionFactory(connectionFactory);
                logger.error(ex.getMessage(), ex);
                throw new SubscribeTopicException(destinationName, subVo.getName(), ex);
            }
        }
    }

    @Override
    public void reconnect(SubscribeVo subscribeVo) throws SubscribeTopicException {
        destroy(subscribeVo);
        create(subscribeVo);
    }

    @Override
    public boolean isRunning(SubscribeVo subscribeVo) {
        return consumerMap.containsKey(SubscribeManager.localConsumerKey(subscribeVo));
    }

    @Override
    public void destroy(SubscribeVo subscribeVo) {
        String consumerKey = SubscribeManager.localConsumerKey(subscribeVo);
        Object lock = consumerLockMap.computeIfAbsent(consumerKey, id -> new Object());
        synchronized (lock) {
            ArtemisTopicConsumerHolder holder = consumerMap.remove(consumerKey);
            if (holder != null) {
                holder.close();
            }
        }
    }

    /** 旧接口继续记录异常，不让消息发送失败打断原调用方。 */
    @Override
    public void send(String topicName, String content) {
        try {
            sendInternal(topicName, content, false);
        } catch (Exception ex) {
            logger.error("发送消息到 Artemis 失败，异常：{}", ex.getMessage(), ex);
        }
    }

    /** 发送持久化文本消息，并等待代理确认；目的地沿用既有租户命名规则。 */
    @Override
    public MqSendResultVo sendWithResult(String topicName, String content) throws Exception {
        return sendInternal(topicName, content, true);
    }

    /** 共享发送和释放逻辑，仅严格确认路径覆盖连接工厂的超时及重连策略。 */
    private MqSendResultVo sendInternal(String topicName, String content, boolean waitForResult) throws Exception {
        if (StringUtils.isBlank(topicName)) {
            throw new IllegalArgumentException("消息目标名称不能为空");
        }
        String destinationName = buildTopicName(TenantContext.get().getTenantUuid(), topicName);
        ActiveMQConnectionFactory connectionFactory = null;
        Connection connection = null;
        Session session = null;
        MessageProducer producer = null;
        boolean restoreInterrupt = false;
        try {
            connectionFactory = createSendConnectionFactory();
            if (waitForResult) {
                connectionFactory.setBlockOnDurableSend(true);
                connectionFactory.setCallTimeout(30000L);
                connectionFactory.setCallFailoverTimeout(30000L);
                connectionFactory.setInitialConnectAttempts(1);
                connectionFactory.setReconnectAttempts(0);
            }
            connection = connectionFactory.createConnection();
            connection.start();
            session = connection.createSession(false, Session.AUTO_ACKNOWLEDGE);
            Topic destination = session.createTopic(destinationName);
            producer = session.createProducer(destination);
            TextMessage message = session.createTextMessage(content);
            producer.setDeliveryMode(DeliveryMode.PERSISTENT);
            producer.send(message);
            if (!waitForResult) {
                return null;
            }
            MqSendResultVo result = new MqSendResultVo();
            result.setHandler(getName());
            result.setDestination(destinationName);
            result.setMessageId(message.getJMSMessageID());
            return result;
        } catch (JMSException ex) {
            Throwable cause = ex;
            // Artemis 同时可能使用 cause 或 JMS linkedException 包装超时及线程中断。
            for (int depth = 0; cause != null && depth < 16; depth++) {
                if (cause instanceof InterruptedException || cause instanceof ActiveMQInterruptedException) {
                    restoreInterrupt = true;
                    Thread.currentThread().interrupt();
                    throw new MqSendUnconfirmedException(getName(), destinationName, "等待Artemis发送确认被中断：" + destinationName, ex);
                }
                if (cause instanceof java.util.concurrent.TimeoutException
                        || cause instanceof ActiveMQException
                        && ((ActiveMQException) cause).getType() == ActiveMQExceptionType.CONNECTION_TIMEDOUT) {
                    throw new MqSendUnconfirmedException(getName(), destinationName, "等待Artemis发送确认超时：" + destinationName, ex);
                }
                if (cause.getCause() != null) {
                    cause = cause.getCause();
                } else if (cause instanceof JMSException) {
                    cause = ((JMSException) cause).getLinkedException();
                } else {
                    cause = null;
                }
            }
            throw ex;
        } finally {
            JmsUtils.closeMessageProducer(producer);
            JmsUtils.closeSession(session);
            JmsUtils.closeConnection(connection);
            closeConnectionFactory(connectionFactory);
            if (restoreInterrupt) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** 创建独立发送连接工厂，测试可替换连接边界，消费者配置不受影响。 */
    protected ActiveMQConnectionFactory createSendConnectionFactory() {
        return createConnectionFactory();
    }

    @Override
    public boolean isEnable() {
        return StringUtils.isNotBlank(Config.JMS_URL());
    }

    @Override
    public List<HealthcheckResultVo> healthCheck(SubscribeVo subVo) {
        List<HealthcheckResultVo> resultList = new ArrayList<>();
        String destinationName = buildTopicName(TenantContext.get().getTenantUuid(), subVo.getTopicName());
        ActiveMQConnectionFactory connectionFactory = null;
        Connection connection = null;
        Session session = null;
        try {
            connectionFactory = createConnectionFactory();
            connection = connectionFactory.createConnection();
            connection.start();
            session = connection.createSession(false, Session.AUTO_ACKNOWLEDGE);
            session.createTopic(destinationName);
            resultList.add(new HealthcheckResultVo("ActiveMQ Artemis Topic连接正常", "normal"));
        } catch (Exception ex) {
            logger.error(ex.getMessage(), ex);
            resultList.add(new HealthcheckResultVo("健康检查失败，异常：" + ex.getMessage(), "error"));
        } finally {
            JmsUtils.closeSession(session);
            JmsUtils.closeConnection(connection);
            closeConnectionFactory(connectionFactory);
        }
        return resultList;
    }

    private ActiveMQConnectionFactory createConnectionFactory() {
        if (StringUtils.isNotBlank(Config.JMS_USER())) {
            return new ActiveMQConnectionFactory(Config.JMS_URL(), Config.JMS_USER(), Config.JMS_PASSWORD());
        }
        return new ActiveMQConnectionFactory(Config.JMS_URL());
    }

    private static String buildTopicName(String tenantUuid, String topicName) {
        if (StringUtils.isBlank(tenantUuid)) {
            throw new IllegalArgumentException("租户UUID不能为空，无法构建 Artemis Topic");
        }
        if (StringUtils.isBlank(topicName)) {
            throw new IllegalArgumentException("Topic名称不能为空");
        }
        return tenantUuid + "/" + topicName;
    }

    private static MessageConsumer createConsumer(Session session, Topic topic, String subscriptionName, boolean durable)
            throws JMSException {
        if (durable) {
            return session.createSharedDurableConsumer(topic, subscriptionName);
        }
        return session.createSharedConsumer(topic, subscriptionName);
    }

    private static String buildSubscriptionName(String tenantUuid, SubscribeVo subVo) {
        String name = tenantUuid + "_" + subVo.getName();
        return name.replaceAll("[^a-zA-Z0-9_\\-.]", "_");
    }

    private static Boolean isDurable(SubscribeVo subVo) {
        return subVo != null && Integer.valueOf(1).equals(subVo.getIsDurable());
    }

    private static void closeConnectionFactory(ActiveMQConnectionFactory connectionFactory) {
        if (connectionFactory == null) {
            return;
        }
        try {
            connectionFactory.close();
        } catch (Exception ex) {
            logger.error("关闭 Artemis Topic 连接工厂失败: {}", ex.getMessage(), ex);
        }
    }

    private static final class ArtemisTopicConsumerHolder implements AutoCloseable {
        private final ActiveMQConnectionFactory connectionFactory;
        private final Connection connection;
        private final Session session;
        private final MessageConsumer consumer;

        private ArtemisTopicConsumerHolder(ActiveMQConnectionFactory connectionFactory, Connection connection, Session session, MessageConsumer consumer) {
            this.connectionFactory = connectionFactory;
            this.connection = connection;
            this.session = session;
            this.consumer = consumer;
        }

        @Override
        public void close() {
            JmsUtils.closeMessageConsumer(consumer);
            JmsUtils.closeSession(session);
            JmsUtils.closeConnection(connection);
            closeConnectionFactory(connectionFactory);
        }
    }
}
