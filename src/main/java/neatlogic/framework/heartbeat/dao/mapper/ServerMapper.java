package neatlogic.framework.heartbeat.dao.mapper;

import neatlogic.framework.dao.aop.UseMasterDatabase;
import neatlogic.framework.heartbeat.dto.ServerClusterVo;
import neatlogic.framework.heartbeat.dto.ServerCounterVo;
import org.apache.ibatis.annotations.Param;

import java.util.Date;
import java.util.List;

@UseMasterDatabase
public interface ServerMapper {
    //SELECT
    List<Integer> getInactivatedServerIdList(@Param("fromServerId") int fromServerId, @Param("threshold") int threshold);

    ServerClusterVo getServerLockByServerId(Integer serverId);

    List<ServerClusterVo> getOtherStartUpServerByServerId(Integer serverId);

    List<ServerClusterVo> getAllServerList();

    List<Integer> getStartupServerIdListByGroup(String serverGroup);

    String getUserFunctionValue();

    //UPDATE
    int updateServerByServerId(ServerClusterVo server);

    int updateServerHostByServerId(ServerClusterVo serverClusterVo);

    int resetCounterByToServerId(int toServerId);

    int updateServerHeartbeatTimeByServerId(int scheduleServerId);

    int updateServerHeartbeatTimeAndServerGroupByServerId(@Param("serverId") int serverId, @Param("serverGroup") String serverGroup);

    //INSERT
    int insertServer(ServerClusterVo server);

    int insertServerCounter(ServerCounterVo serverCounter);

    int insertServerRunTime(@Param("serverId") Integer serverId, @Param("startTime") Date startTime);

    //DELETE
    /** 主库调用不会延续外层事务，必须在同一条 SQL 中校验停机状态并删除。 */
    int deleteStoppedServerByServerId(@Param("serverId") Integer serverId);

    /** 独立清理已删除节点的双向 MEMORY 心跳计数，保留重新注册节点的计数。 */
    int deleteCounterByServerId(@Param("serverId") Integer serverId);

    int deleteCounterByToServerId(int serverId);
}
