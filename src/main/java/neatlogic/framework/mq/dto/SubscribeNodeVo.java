package neatlogic.framework.mq.dto;

import java.util.Date;

/** 当前租户的节点订阅配置及管理页展示字段。 */
public class SubscribeNodeVo {
    private Integer serverId;
    private int isExcluded;
    private long revision;
    private String lcu;
    private Date lcd;
    private String ip;
    private String status;
    private int diagnosticCount;
    private int unresolvedCount;

    public Integer getServerId() {
        return serverId;
    }

    public void setServerId(Integer serverId) {
        this.serverId = serverId;
    }

    public int getIsExcluded() {
        return isExcluded;
    }

    public void setIsExcluded(int isExcluded) {
        this.isExcluded = isExcluded;
    }

    public long getRevision() {
        return revision;
    }

    public void setRevision(long revision) {
        this.revision = revision;
    }

    public String getLcu() {
        return lcu;
    }

    public void setLcu(String lcu) {
        this.lcu = lcu;
    }

    public Date getLcd() {
        return lcd;
    }

    public void setLcd(Date lcd) {
        this.lcd = lcd;
    }

    public String getIp() {
        return ip;
    }

    public void setIp(String ip) {
        this.ip = ip;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public int getDiagnosticCount() {
        return diagnosticCount;
    }

    public void setDiagnosticCount(int diagnosticCount) {
        this.diagnosticCount = diagnosticCount;
    }

    public int getUnresolvedCount() {
        return unresolvedCount;
    }

    public void setUnresolvedCount(int unresolvedCount) {
        this.unresolvedCount = unresolvedCount;
    }
}
