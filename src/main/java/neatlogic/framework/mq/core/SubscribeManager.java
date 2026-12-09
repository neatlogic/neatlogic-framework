package neatlogic.framework.mq.core;

import neatlogic.framework.asynchronization.thread.NeatLogicThread;
import neatlogic.framework.asynchronization.threadlocal.TenantContext;
import neatlogic.framework.asynchronization.threadpool.CachedThreadPool;
import neatlogic.framework.common.RootComponent;
import neatlogic.framework.common.config.Config;
import neatlogic.framework.dao.mapper.TenantMapper;
import neatlogic.framework.dto.TenantVo;
import neatlogic.framework.exception.mq.MqHandlerNotEnableException;
import neatlogic.framework.exception.mq.MqHandlerNotFoundException;
import neatlogic.framework.exception.mq.SubscribeHandlerNotFoundException;
import neatlogic.framework.mq.dao.mapper.MqSubscribeMapper;
import neatlogic.framework.mq.dao.mapper.MqSubscribeNodeMapper;
import neatlogic.framework.mq.dto.SubscribeNodeDiagnosticVo;
import neatlogic.framework.mq.dto.SubscribeVo;
import neatlogic.framework.transaction.core.AfterTransactionJob;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.annotation.Resource;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** 按租户同步本节点的消费者，管理员维护的订阅状态只读。 */
@RootComponent
public final class SubscribeManager {
    private static final Logger logger = LoggerFactory.getLogger(SubscribeManager.class);

    @Resource
    private MqSubscribeMapper mqSubscribeMapper;
    @Resource
    private MqSubscribeNodeMapper mqSubscribeNodeMapper;
    @Resource
    private TenantMapper tenantMapper;
    @Resource
    private PlatformTransactionManager transactionManager;

    private final Map<String, TenantSubscriptions> tenantSubscriptions = new ConcurrentHashMap<>();
    private final Set<String> queuedTenantSyncs = ConcurrentHashMap.newKeySet();

    /** 内置订阅的历史 ID 可能在不同租户中相同，本地消费者必须按租户隔离。 */
    public static String localConsumerKey(SubscribeVo subscribeVo) {
        return TenantContext.get().getTenantUuid() + ":" + subscribeVo.getId();
    }

    /** 读取已提交的本租户节点策略，缺省为可参与。 */
    public boolean isCurrentNodeExcluded() {
        return Objects.equals(mqSubscribeNodeMapper.getNodeExclusion(Config.SCHEDULE_SERVER_ID), 1);
    }

    /** 仅在管理事务提交之后执行本地同步。 */
    public void synchronizeAfterCommit() {
        new AfterTransactionJob<String>("MQ-SUBSCRIBE-SYNC").execute(
                TenantContext.get().getTenantUuid(), tenantUuid -> scheduleCurrentTenantSync(), true);
    }

    /** 停用后合并消费线程的同步请求，并在其他线程安全关闭消费者。 */
    public void scheduleCurrentTenantSync() {
        String tenantUuid = TenantContext.get().getTenantUuid();
        if (!queuedTenantSyncs.add(tenantUuid)) {
            return;
        }
        CachedThreadPool.execute(new NeatLogicThread("MQ-SUBSCRIBE-SYNC") {
            @Override
            protected void execute() {
                try {
                    synchronizeCurrentTenant();
                } finally {
                    queuedTenantSyncs.remove(tenantUuid);
                }
            }
        });
    }

    /** 定时检查及节点失联处理共用本地同步入口。 */
    public void synchronizeActiveTenants() {
        try {
            for (TenantVo tenant : tenantMapper.getAllActiveTenant()) {
                if (Thread.currentThread().isInterrupted()) {
                    return;
                }
                TenantContext.get().switchTenant(tenant.getUuid());
                synchronizeCurrentTenant();
            }
        } catch (Exception ex) {
            logger.error("读取MQ订阅租户失败，serverId={}", Config.SCHEDULE_SERVER_ID, ex);
        }
    }

    /** 串行协调本租户的创建、重连和关闭，策略读取失败时保留已有连接。 */
    public void synchronizeCurrentTenant() {
        String tenantUuid = TenantContext.get().getTenantUuid();
        TenantSubscriptions state = tenantSubscriptions.computeIfAbsent(tenantUuid, key -> new TenantSubscriptions());
        synchronized (state) {
            try {
                List<SubscribeVo> desired = List.of();
                if (!isCurrentNodeExcluded()) {
                    desired = mqSubscribeMapper.listActiveSubscriptions();
                }
                flushDiagnostics(state);
                synchronizeConsumers(state, desired);
                flushDiagnostics(state);
            } catch (Exception ex) {
                logger.error("同步MQ订阅失败，tenant={}，serverId={}", tenantUuid, Config.SCHEDULE_SERVER_ID, ex);
            }
        }
    }

    /** 先移除已停用、排除或定义变更的消费者，再补齐仍应运行的订阅。 */
    private void synchronizeConsumers(TenantSubscriptions state, List<SubscribeVo> desiredList) {
        Map<Long, SubscribeVo> desiredById = new LinkedHashMap<>();
        for (SubscribeVo desired : desiredList) {
            desiredById.put(desired.getId(), desired);
        }
        stopObsoleteConsumers(state, desiredById);
        for (SubscribeVo desired : desiredById.values()) {
            if (Thread.currentThread().isInterrupted()) {
                return;
            }
            if (!ensureConsumer(state, desired)) {
                stopObsoleteConsumers(state, new HashMap<>());
                return;
            }
        }
    }

    /** 关闭不再符合当前期望配置的消费者。 */
    private void stopObsoleteConsumers(TenantSubscriptions state, Map<Long, SubscribeVo> desiredById) {
        state.attempted.values().removeIf(previous -> {
            SubscribeVo desired = desiredById.get(previous.getId());
            if (desired != null && sameDefinition(previous, desired)) {
                return false;
            }
            try {
                IMqHandler handler = MqHandlerFactory.getMqHandler(previous.getHandler());
                if (handler != null) {
                    handler.destroy(previous);
                }
                return true;
            } catch (Exception ex) {
                // 关闭失败时保留旧记录以便重试，避免同时运行新旧消费者。
                logger.error("关闭MQ订阅失败，tenant={}，serverId={}，subscribeId={}",
                        TenantContext.get().getTenantUuid(), Config.SCHEDULE_SERVER_ID, previous.getId(), ex);
                desiredById.remove(previous.getId());
                return false;
            }
        });
    }

    /** 比较会影响消费者行为的配置，说明文字变化不重建连接。 */
    private boolean sameDefinition(SubscribeVo left, SubscribeVo right) {
        return Objects.equals(left.getName(), right.getName())
                && Objects.equals(left.getHandler(), right.getHandler())
                && Objects.equals(left.getClassName(), right.getClassName())
                && Objects.equals(left.getTopicName(), right.getTopicName())
                && Objects.equals(left.getIsDurable(), right.getIsDurable())
                && Objects.equals(left.getConfig(), right.getConfig());
    }

    /** 根据本节点的实际尝试记录区分创建和重连。 */
    private boolean ensureConsumer(TenantSubscriptions state, SubscribeVo desired) {
        IMqHandler handler = MqHandlerFactory.getMqHandler(desired.getHandler());
        if (handler != null && handler.isEnable() && handler.isRunning(desired)) {
            return true;
        }
        // 单次连接可能一直等到代理超时。连接间重读规则，避免排除后还逐条尝试。
        if (isCurrentNodeExcluded()) {
            return false;
        }
        SubscribeVo previous = state.attempted.putIfAbsent(desired.getId(), desired);
        String stage = "create";
        try {
            if (previous != null) {
                stage = "reconnect";
            }
            if (handler == null) {
                throw new MqHandlerNotFoundException(desired.getHandler());
            }
            if (!handler.isEnable()) {
                throw new MqHandlerNotEnableException(handler.getLabel());
            }
            if (previous == null) {
                if (!handler.create(desired)) {
                    throw new IllegalStateException("MQ处理器未创建消费者");
                }
            } else {
                handler.reconnect(desired);
            }
            SubscribeNodeDiagnosticVo recovery = diagnosticIdentity(desired);
            recovery.setRecoveredAt(new Date());
            state.pendingRecoveries.put(desired.getId(), recovery);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (Exception ex) {
            recordFailure(state, desired, stage, ex);
        }
        return true;
    }

    /** 保存可显示给租户运维人员的摘要，完整异常仍写入本节点日志。 */
    private void recordFailure(TenantSubscriptions state, SubscribeVo subscribe, String stage, Exception error) {
        logger.error("MQ订阅失败，tenant={}，serverId={}，subscribeId={}，stage={}",
                TenantContext.get().getTenantUuid(), Config.SCHEDULE_SERVER_ID, subscribe.getId(), stage, error);
        Throwable rootCause = ExceptionUtils.getRootCause(error);
        if (rootCause == null) {
            rootCause = error;
        }
        SubscribeNodeDiagnosticVo diagnostic = diagnosticIdentity(subscribe);
        diagnostic.setSubscribeName(subscribe.getName());
        diagnostic.setTopicName(subscribe.getTopicName());
        diagnostic.setHandler(StringUtils.defaultString(subscribe.getHandler()));
        diagnostic.setStage(stage);
        diagnostic.setExceptionType(rootCause.getClass().getName());
        diagnostic.setReason(safeReason(error, rootCause));
        Date now = new Date();
        diagnostic.setLastFailedAt(now);
        diagnostic.setFirstFailedAt(now);
        SubscribeNodeDiagnosticVo pending = state.pendingFailures.put(subscribe.getId(), diagnostic);
        if (pending != null && !state.pendingRecoveries.containsKey(subscribe.getId())) {
            diagnostic.setFirstFailedAt(pending.getFirstFailedAt());
        }
        state.pendingRecoveries.remove(subscribe.getId());
    }

    /** 仅持久化固定的分类摘要，避免落库连接地址、凭证或代理返回的任意文本。 */
    private String safeReason(Exception error, Throwable rootCause) {
        String type = rootCause.getClass().getSimpleName().toLowerCase(Locale.ROOT);
        String message = StringUtils.defaultString(rootCause.getMessage()).toLowerCase(Locale.ROOT);
        if (error instanceof MqHandlerNotEnableException || error instanceof MqHandlerNotFoundException
                || error instanceof SubscribeHandlerNotFoundException) {
            return "handlerUnavailable";
        }
        if (type.contains("timeout") || message.contains("timed out") || message.contains("timeout")) {
            return "timeout";
        }
        if (message.contains("connection refused")) {
            return "connectionRefused";
        }
        if (type.contains("auth") || type.contains("security") || message.contains("not authorized")) {
            return "authorization";
        }
        if (type.contains("connect") || type.contains("unknownhost") || message.contains("failed to connect")) {
            return "connectionFailed";
        }
        return "subscribeFailed";
    }

    /** 诊断记录仅对应当前节点和当前订阅。 */
    private SubscribeNodeDiagnosticVo diagnosticIdentity(SubscribeVo subscribe) {
        SubscribeNodeDiagnosticVo diagnostic = new SubscribeNodeDiagnosticVo();
        diagnostic.setServerId(Config.SCHEDULE_SERVER_ID);
        diagnostic.setSubscribeId(subscribe.getId());
        return diagnostic;
    }

    /** 独立写入诊断，数据库暂时不可写时保留待写结果并在下轮重试。 */
    private void flushDiagnostics(TenantSubscriptions state) {
        state.pendingFailures.values().removeIf(diagnostic -> {
            try {
                // 根容器不启用注解事务，这里显式持有父订阅行锁直至写入完成。
                new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                    if (mqSubscribeMapper.lockSubscribeById(diagnostic.getSubscribeId()) != null) {
                        mqSubscribeNodeMapper.upsertDiagnostic(diagnostic);
                    }
                });
                return true;
            } catch (Exception ex) {
                logDiagnosticWriteFailure(diagnostic, ex);
                return false;
            }
        });
        state.pendingRecoveries.values().removeIf(diagnostic -> {
            if (state.pendingFailures.containsKey(diagnostic.getSubscribeId())) {
                return false;
            }
            try {
                mqSubscribeNodeMapper.markRecovered(diagnostic);
                return true;
            } catch (Exception ex) {
                logDiagnosticWriteFailure(diagnostic, ex);
                return false;
            }
        });
    }

    /** 记录写入失败的定位信息，避免把数据库故障当成 MQ 故障。 */
    private void logDiagnosticWriteFailure(SubscribeNodeDiagnosticVo diagnostic, Exception error) {
        logger.error("写入MQ订阅诊断失败，tenant={}，serverId={}，subscribeId={}",
                TenantContext.get().getTenantUuid(), diagnostic.getServerId(), diagnostic.getSubscribeId(), error);
    }

    /** 这些状态仅由当前租户的同步任务串行读写。 */
    private static class TenantSubscriptions {
        private final Map<Long, SubscribeVo> attempted = new HashMap<>();
        private final Map<Long, SubscribeNodeDiagnosticVo> pendingFailures = new HashMap<>();
        private final Map<Long, SubscribeNodeDiagnosticVo> pendingRecoveries = new HashMap<>();
    }
}
