package neatlogic.framework.mq.dto;

import neatlogic.framework.common.dto.BasePageVo;

import java.util.Date;

/** 单个节点对单条订阅最近一次故障的记录。 */
public class SubscribeNodeDiagnosticVo extends BasePageVo {
    private Integer serverId;
    private Long subscribeId;
    private String subscribeName;
    private String topicName;
    private String handler;
    private String stage;
    private String exceptionType;
    private String reason;
    private Date firstFailedAt;
    private Date lastFailedAt;
    private Date recoveredAt;
    private int isExcluded;
    private int isActive;
    private int unresolvedCount;

    public Integer getServerId() {
        return serverId;
    }

    public void setServerId(Integer serverId) {
        this.serverId = serverId;
    }

    public Long getSubscribeId() {
        return subscribeId;
    }

    public void setSubscribeId(Long subscribeId) {
        this.subscribeId = subscribeId;
    }

    public String getSubscribeName() {
        return subscribeName;
    }

    public void setSubscribeName(String subscribeName) {
        this.subscribeName = subscribeName;
    }

    public String getTopicName() {
        return topicName;
    }

    public void setTopicName(String topicName) {
        this.topicName = topicName;
    }

    public String getHandler() {
        return handler;
    }

    public void setHandler(String handler) {
        this.handler = handler;
    }

    public String getStage() {
        return stage;
    }

    public void setStage(String stage) {
        this.stage = stage;
    }

    public String getExceptionType() {
        return exceptionType;
    }

    public void setExceptionType(String exceptionType) {
        this.exceptionType = exceptionType;
    }

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }

    public Date getFirstFailedAt() {
        return firstFailedAt;
    }

    public void setFirstFailedAt(Date firstFailedAt) {
        this.firstFailedAt = firstFailedAt;
    }

    public Date getLastFailedAt() {
        return lastFailedAt;
    }

    public void setLastFailedAt(Date lastFailedAt) {
        this.lastFailedAt = lastFailedAt;
    }

    public Date getRecoveredAt() {
        return recoveredAt;
    }

    public void setRecoveredAt(Date recoveredAt) {
        this.recoveredAt = recoveredAt;
    }

    public int getIsExcluded() {
        return isExcluded;
    }

    public void setIsExcluded(int isExcluded) {
        this.isExcluded = isExcluded;
    }

    public int getIsActive() {
        return isActive;
    }

    public void setIsActive(int isActive) {
        this.isActive = isActive;
    }

    public int getUnresolvedCount() {
        return unresolvedCount;
    }

    public void setUnresolvedCount(int unresolvedCount) {
        this.unresolvedCount = unresolvedCount;
    }
}
