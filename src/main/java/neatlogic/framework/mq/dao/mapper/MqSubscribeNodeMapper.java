package neatlogic.framework.mq.dao.mapper;

import neatlogic.framework.mq.dto.SubscribeNodeDiagnosticVo;
import neatlogic.framework.mq.dto.SubscribeNodeVo;

import java.util.List;

/** 读写订阅节点策略和诊断，两类操作各自维护对应的表。 */
public interface MqSubscribeNodeMapper {
    Integer getNodeExclusion(int serverId);

    List<SubscribeNodeVo> listNodePolicies();

    void ensureNodePolicy(SubscribeNodeVo node);

    long lockNodeRevision(int serverId);

    void updateNodePolicy(SubscribeNodeVo node);

    void upsertDiagnostic(SubscribeNodeDiagnosticVo diagnostic);

    void markRecovered(SubscribeNodeDiagnosticVo diagnostic);

    void deleteDiagnosticsOfSubscribe(Long subscribeId);

    int searchDiagnosticCount(SubscribeNodeDiagnosticVo filter);

    List<SubscribeNodeDiagnosticVo> searchDiagnostic(SubscribeNodeDiagnosticVo filter);

    List<SubscribeNodeDiagnosticVo> countUnresolvedBySubscribeIdList(List<Long> subscribeIdList);
}
