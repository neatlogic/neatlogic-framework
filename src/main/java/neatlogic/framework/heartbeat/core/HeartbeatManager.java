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

package neatlogic.framework.heartbeat.core;

import com.mysql.cj.conf.ConnectionUrl;
import com.mysql.cj.conf.HostInfo;
import com.mysql.cj.exceptions.CJException;
import neatlogic.framework.applicationlistener.core.ModuleInitializedListenerBase;
import neatlogic.framework.asynchronization.thread.NeatLogicThread;
import neatlogic.framework.asynchronization.threadlocal.TenantContext;
import neatlogic.framework.asynchronization.threadpool.CachedThreadPool;
import neatlogic.framework.bootstrap.NeatLogicWebApplicationContext;
import neatlogic.framework.common.RootComponent;
import neatlogic.framework.common.config.Config;
import neatlogic.framework.common.constvalue.systemuser.SystemUser;
import neatlogic.framework.dao.mapper.TenantMapper;
import neatlogic.framework.dto.TenantVo;
import neatlogic.framework.heartbeat.dao.mapper.ServerMapper;
import neatlogic.framework.heartbeat.dao.mapper.TenantServerMapper;
import neatlogic.framework.heartbeat.dto.ServerClusterVo;
import neatlogic.framework.heartbeat.dto.ServerCounterVo;
import neatlogic.framework.transaction.util.TransactionUtil;
import neatlogic.framework.util.$;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.TransactionStatus;

import javax.annotation.Resource;
import java.io.IOException;
import java.net.*;
import java.util.*;
import java.util.Map.Entry;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

@RootComponent
public class HeartbeatManager extends ModuleInitializedListenerBase {
    private final Logger logger = LoggerFactory.getLogger(HeartbeatManager.class);

    // 记录服务器启动时间
    public static final Date START_TIME = new Date();

    @Resource
    private ServerMapper serverMapper;

    @Resource
    private TenantServerMapper tenantServerMapper;

    @Resource
    private TenantMapper tenantMapper;

    @Resource
    private TransactionUtil transactionUtil;//强迫TransactionUtil先加载，否则可能会出现空指针

    private static final Set<IHeartbreakHandler> set = new HashSet<>();

    public final void myInit() {
        // 在重置节点状态和启动心跳前准备注册 IP，并完成重复 ID 校验。
        String ip = getServerIp();
        // 服务器重启时，先重置与自己相关的数据
        getServerLock(Config.SCHEDULE_SERVER_ID);
        // 重新插入一条服务器信息
        ServerClusterVo server = new ServerClusterVo();
        server.setServerId(Config.SCHEDULE_SERVER_ID);
        server.setStatus(ServerClusterVo.STARTUP);
        server.setFcu(SystemUser.SYSTEM.getUserUuid());
        server.setLcu(SystemUser.SYSTEM.getUserUuid());
        server.setHeartbeatRate(Config.SERVER_HEARTBEAT_RATE());
        server.setHeartbeatThreshold(Config.SERVER_HEARTBEAT_THRESHOLD());
        server.setIp(ip);
        server.setStartTime(START_TIME);
        server.setServerGroup(Config.SCHEDULE_SERVER_GROUP());
        serverMapper.insertServer(server);
//        serverMapper.insertServerRunTime(Config.SCHEDULE_SERVER_ID, START_TIME);
        ScheduledExecutorService heartbeatService = Executors.newScheduledThreadPool(1, r -> {
            Thread t = new Thread(r);
            t.setDaemon(true);
            return t;
        });
        NeatLogicThread runnable = new NeatLogicThread("HEARTBEAT") {
            @Override
            protected void execute() {
                try {
                    // 查找故障服务器
                    List<Integer> serverIdList = serverMapper.getInactivatedServerIdList(Config.SCHEDULE_SERVER_ID, Config.SERVER_HEARTBEAT_THRESHOLD());
                    if (CollectionUtils.isNotEmpty(serverIdList)) {
                        // 只会接管同组的故障服务器
                        List<Integer> sameGroupServerIdList = getSameGroupStartupServerIdList();
                        for (Integer serverId : serverIdList) {
                            if (!sameGroupServerIdList.contains(serverId)) {
                                continue;
                            }
                            if (getServerLock(serverId)) {
                                // 如果抢到锁，开始处理
                                for (IHeartbreakHandler observer : set) {
                                    CachedThreadPool.execute(new HeartbreakHandlerThread(observer, serverId));
                                }
                            }
                        }
                    }
                    // 将自己的计数器清零
                    serverMapper.resetCounterByToServerId(Config.SCHEDULE_SERVER_ID);
                    // 查出正常服务器及计数器加一后的值
                    List<ServerClusterVo> serverList = serverMapper.getAllServerList();
                    for (ServerClusterVo serverClusterVo : serverList) {
                        if (Objects.equals(serverClusterVo.getServerId(), Config.SCHEDULE_SERVER_ID)) {
                            if (!Objects.equals(serverClusterVo.getServerGroup(), Config.SCHEDULE_SERVER_GROUP())) {
                                logger.error("应用服务{}所在组为{}，但在数据库表`server_status`中server_group字段值为{}", Config.SCHEDULE_SERVER_ID, Config.SCHEDULE_SERVER_GROUP(), serverClusterVo.getServerGroup());
                            }
                            continue;
                        }
                        if (Objects.equals(serverClusterVo.getStatus(), ServerClusterVo.STARTUP)) {
                            ServerCounterVo serverCounterVo = new ServerCounterVo();
                            serverCounterVo.setFromServerId(Config.SCHEDULE_SERVER_ID);
                            serverCounterVo.setToServerId(serverClusterVo.getServerId());
                            serverCounterVo.setCounter(1);
                            serverMapper.insertServerCounter(serverCounterVo);
                        }
                    }
                    serverMapper.updateServerHeartbeatTimeAndServerGroupByServerId(Config.SCHEDULE_SERVER_ID, Config.SCHEDULE_SERVER_GROUP());
//                    serverMapper.updateServerHeartbeatTimeByServerId(Config.SCHEDULE_SERVER_ID);
//                    serverMapper.insertServerRunTime(Config.SCHEDULE_SERVER_ID, START_TIME);
//                    insertTenantServerRunTime();
                } catch (Exception e) {
                    logger.error(e.getMessage(), e);
                }
            }
        };
        runnable.setNeedAwaitAdvance(false);
        heartbeatService.scheduleAtFixedRate(runnable, Config.SERVER_HEARTBEAT_RATE(), Config.SERVER_HEARTBEAT_RATE(), TimeUnit.SECONDS);
    }

    /**
     * @param serverId 故障服务器id
     * @return boolean
     * @Description: 将故障服务器状态设置为停止，删除与该服务器相关的计数器数据
     */
    private boolean getServerLock(Integer serverId) {
        TransactionStatus transactionStatus = TransactionUtil.openTx();
        boolean returnVal = false;
        try {
            ServerClusterVo serverVo = serverMapper.getServerLockByServerId(serverId);
            if (serverVo != null) {
                if (ServerClusterVo.STARTUP.equals(serverVo.getStatus())) {
                    serverVo.setStatus(ServerClusterVo.STOP);
                    serverVo.setFcu(SystemUser.SYSTEM.getUserUuid());
                    serverVo.setLcu(SystemUser.SYSTEM.getUserUuid());
                    serverMapper.updateServerByServerId(serverVo);
                    returnVal = true;
                }
            }
            TransactionUtil.commitTx(transactionStatus);
        } catch (Exception e) {
            logger.error(e.getMessage(), e);
            TransactionUtil.rollbackTx(transactionStatus);
        }
        if (returnVal) {
            // `server_counter`是内存表，不支持事务，不能与其他支持事务的表在同个事务里更新数据
            serverMapper.deleteCounterByToServerId(serverId);
        }
        return returnVal;
    }

    private List<Integer> getSameGroupStartupServerIdList() {
        List<Integer> serverIdList = serverMapper.getStartupServerIdListByGroup(Config.SCHEDULE_SERVER_GROUP());
        if (!serverIdList.contains(Config.SCHEDULE_SERVER_ID)) {
            serverIdList.add(Config.SCHEDULE_SERVER_ID);
        }
        return serverIdList;
    }

    private void insertTenantServerRunTime() {
        List<TenantVo> tenantList = tenantMapper.getAllActiveTenant();
        for (TenantVo tenantVo : tenantList) {
            TenantContext.get().switchTenant(tenantVo.getUuid());
            tenantServerMapper.insertTenantServerRunTime(Config.SCHEDULE_SERVER_ID, START_TIME);
        }
    }

    @Override
    public void onInitialized(NeatLogicWebApplicationContext context) {
        // 找出所有实现ServerObserver接口的类
        Map<String, IHeartbreakHandler> serverObserverMap = context.getBeansOfType(IHeartbreakHandler.class);
        for (Entry<String, IHeartbreakHandler> entry : serverObserverMap.entrySet()) {
            set.add(entry.getValue());
        }
    }

    /** 每次启动按 db.url 的首个主机获取本机路由单 IP，配置开关只控制重复服务器 ID 校验。 */
    private String getServerIp() {
        String remoteHost = Config.DB_HOST();
        int remotePort = Config.DB_PORT();
        if (StringUtils.isNotBlank(Config.DB_URL())) {
            try {
                // 使用驱动解析默认主机 localhost、默认端口 3306、IPv6 及主机专属参数。
                ConnectionUrl connectionUrl = ConnectionUrl.getConnectionUrlInstance(Config.DB_URL(), null);
                ConnectionUrl.Type type = connectionUrl.getType();
                if (type == ConnectionUrl.Type.SINGLE_CONNECTION
                        || type == ConnectionUrl.Type.FAILOVER_CONNECTION
                        || type == ConnectionUrl.Type.LOADBALANCE_CONNECTION
                        || type == ConnectionUrl.Type.REPLICATION_CONNECTION) {
                    // 多主机固定取 URL 原始顺序的首项，不随负载均衡或故障切换调整路由目标。
                    HostInfo hostInfo = connectionUrl.getMainHost();
                    if (hostInfo != null
                            && StringUtils.isNotBlank(hostInfo.getHost())
                            && hostInfo.getPort() >= 1
                            && hostInfo.getPort() <= 65535) {
                        remoteHost = hostInfo.getHost();
                        remotePort = hostInfo.getPort();
                    }
                }
            } catch (CJException | IllegalArgumentException e) {
                // 解析异常可能携带 URL 凭据，只记录异常类型，不输出 URL、异常原文或异常对象。
                logger.error(e.getMessage(), e);
            }
        }
        String ip = getLocalIpByRemoteHost(remoteHost, remotePort);
        // 解析失败仍需用空 IP 执行原重复 ID 检查，不能绕过运行中节点已有的非空 IP。
        if (Config.SCHEDULE_SERVER_ID_CHECK_ENABLE() == 1) {
            ServerClusterVo serverVo = serverMapper.getServerLockByServerId(Config.SCHEDULE_SERVER_ID);
            if (serverVo != null && ServerClusterVo.STARTUP.equals(serverVo.getStatus())
                    && StringUtils.isNotBlank(serverVo.getIp()) && !Objects.equals(serverVo.getIp(), ip)) {
                System.err.println($.t("nfhc.heartbeatmanager.myinit.startupfailureprompt", Config.SCHEDULE_SERVER_ID, serverVo.getIp(), ip));
                System.exit(1);
            }
        }
        return ip;
    }

    /**
     * 获取到指定目标的本机路由单 IP，允许 IPv4、IPv6 及回环地址。
     * UDP connect 只用于选择路由，不发送 UDP 数据报，不要求目标端口监听，也不验证 MySQL 连通性。
     */
    private String getLocalIpByRemoteHost(String remoteHost, int remotePort) {
        try {
            InetAddress remoteAddress = InetAddress.getByName(remoteHost);
            try (DatagramSocket socket = new DatagramSocket()) {
                // SocketAddress 重载直接抛出 SocketException，可被 IOException 捕获，避免包装为 UncheckedIOException 后漏捕。
                socket.connect(new InetSocketAddress(remoteAddress, remotePort));
                InetAddress localAddress = socket.getLocalAddress();
                return localAddress.getHostAddress();
            }
        } catch (IOException e) {
            logger.error(e.getMessage(), e);
        }
        return StringUtils.EMPTY;
    }

}
