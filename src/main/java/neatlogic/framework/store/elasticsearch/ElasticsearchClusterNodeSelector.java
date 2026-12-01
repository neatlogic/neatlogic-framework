/*
 *
 * Copyright (C) 2025  TechSure Co., Ltd.  All Rights Reserved.
 * This file is part of the NeatLogic software.
 * Licensed under the NeatLogic Sustainable Use License (NSUL), Version 4.x – 2025.
 * You may use this file only in compliance with the License.
 * See the LICENSE file distributed with this work for the full license text.
 * Unless required by applicable law or agreed to in writing, software distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License file for the specific language governing permissions and limitations.
 *
 */

package neatlogic.framework.store.elasticsearch;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.http.HttpHost;
import org.apache.http.client.CredentialsProvider;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.conn.ssl.NoopHostnameVerifier;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClients;
import org.elasticsearch.client.Node;
import org.elasticsearch.client.NodeSelector;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** 依据主节点的成员名单过滤已离开集群的配置地址。 */
final class ElasticsearchClusterNodeSelector implements NodeSelector {
    private static final Logger LOGGER = LoggerFactory.getLogger(ElasticsearchClusterNodeSelector.class);
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final long EXCLUSION_MAX_AGE_NANOS = TimeUnit.MINUTES.toNanos(2);
    private static final ThreadPoolExecutor PROBE_EXECUTOR = createProbeExecutor();
    private static final String CLUSTER_STATE_PATH = "/_cluster/state/master_node,nodes"
            + "?local=false&master_timeout=1s&filter_path=master_node,nodes.*.name";
    private static final String LOCAL_NODE_PATH = "/_nodes/_local/http?filter_path=nodes.*.name";
    private static final RequestConfig PROBE_REQUEST_CONFIG = RequestConfig.custom()
            .setConnectTimeout(1000)
            .setSocketTimeout(2000)
            .build();

    private final List<HttpHost> configuredHosts;
    private final SSLContext sslContext;
    private final CredentialsProvider credentialsProvider;
    private final AtomicBoolean refreshing = new AtomicBoolean();
    private volatile Map<HttpHost, Long> excludedHosts = Map.of();
    private volatile boolean stopped;

    /** 保存配置地址和认证信息，成员探测与业务请求独立执行。 */
    ElasticsearchClusterNodeSelector(List<HttpHost> configuredHosts, SSLContext sslContext, CredentialsProvider credentialsProvider) {
        this.configuredHosts = List.copyOf(new LinkedHashSet<>(configuredHosts));
        this.sslContext = sslContext;
        this.credentialsProvider = credentialsProvider;
    }

    /** 保留底层客户端对剩余地址的轮询、故障重试和退避。 */
    @Override
    public void select(Iterable<Node> nodes) {
        Map<HttpHost, Long> excluded = excludedHosts;
        long now = System.nanoTime();
        Iterator<Node> iterator = nodes.iterator();
        while (iterator.hasNext()) {
            Long checkedAt = excluded.get(iterator.next().getHost());
            if (checkedAt != null && now - checkedAt < EXCLUSION_MAX_AGE_NANOS) {
                iterator.remove();
            }
        }
    }

    /** 限制探测线程和积压任务数量，防止慢节点挤占框架业务线程。 */
    private static ThreadPoolExecutor createProbeExecutor() {
        ThreadPoolExecutor executor = new ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(32), task -> {
                    Thread thread = new Thread(task, "ELASTICSEARCH-CLUSTER-MEMBERS");
                    thread.setDaemon(true);
                    return thread;
                });
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }

    /** 在后台刷新，同一个客户端只允许一个探测任务运行。 */
    void refreshAsync() {
        if (stopped || !refreshing.compareAndSet(false, true)) {
            return;
        }
        try {
            PROBE_EXECUTOR.execute(() -> {
                try {
                    refresh(System.nanoTime());
                } catch (RuntimeException e) {
                    LOGGER.debug("Elasticsearch 集群成员检查失败", e);
                } finally {
                    refreshing.set(false);
                }
            });
        } catch (RejectedExecutionException e) {
            // 探测队列满时跳过本轮，下一次正常配置检查仍可提交。
            refreshing.set(false);
        }
    }

    /** 客户端关闭时结束已排队的探测，并阻止旧任务继续发起请求。 */
    void stop() {
        stopped = true;
    }

    /** 使用身份探测之后读取的成员名单，仅更新有充分证据的地址。 */
    void refresh(long startedAtNanos) {
        if (stopped) {
            return;
        }
        Map<HttpHost, Long> previousExcluded = excludedHosts;
        try (CloseableHttpClient probeClient = HttpClients.custom()
                .setSSLContext(sslContext)
                .setSSLHostnameVerifier(NoopHostnameVerifier.INSTANCE)
                .setDefaultCredentialsProvider(credentialsProvider)
                .setDefaultRequestConfig(PROBE_REQUEST_CONFIG)
                .disableAuthCaching()
                .disableAutomaticRetries()
                .disableRedirectHandling()
                .build()) {
            Map<HttpHost, String> nodeIds = new LinkedHashMap<>();
            for (HttpHost host : configuredHosts) {
                JsonNode localNodes = readProbe(probeClient, host, LOCAL_NODE_PATH).path("nodes");
                if (localNodes.isObject() && localNodes.size() == 1) {
                    nodeIds.put(host, localNodes.fieldNames().next());
                }
            }
            if (nodeIds.isEmpty()) {
                return;
            }
            JsonNode members = getClusterMembers(probeClient, nodeIds, previousExcluded);
            if (members == null || stopped) {
                return;
            }
            Map<HttpHost, Long> excluded = new HashMap<>(previousExcluded);
            for (Map.Entry<HttpHost, String> address : nodeIds.entrySet()) {
                if (members.has(address.getValue())) {
                    excluded.remove(address.getKey());
                } else {
                    excluded.put(address.getKey(), startedAtNanos);
                }
            }
            excludedHosts = Map.copyOf(excluded);
            if (!excluded.keySet().equals(previousExcluded.keySet())) {
                LOGGER.debug("Elasticsearch 集群成员检查更新了已排除地址：{}", excluded.keySet());
            }
        } catch (IOException e) {
            LOGGER.debug("关闭 Elasticsearch 集群成员探测客户端失败", e);
        }
    }

    /** 先询问已识别且上次可用的地址，只有至少一个配置地址能对上成员名单才采纳。 */
    private JsonNode getClusterMembers(CloseableHttpClient probeClient, Map<HttpHost, String> nodeIds,
                                       Map<HttpHost, Long> previousExcluded) {
        List<HttpHost> probeOrder = new ArrayList<>(nodeIds.keySet());
        probeOrder.sort(Comparator.comparing(previousExcluded::containsKey));
        for (HttpHost host : probeOrder) {
            JsonNode state = readProbe(probeClient, host, CLUSTER_STATE_PATH);
            JsonNode master = state.path("master_node");
            JsonNode members = state.path("nodes");
            // 核实提供状态的地址属于该名单，避免隔离节点或过期名单排除所有地址。
            if (master.isTextual() && members.isObject() && members.has(master.asText()) && members.has(nodeIds.get(host))) {
                return members;
            }
        }
        return null;
    }

    /** 探测失败时不刷新排除期限，短时抖动和持续失败均可恢复使用配置地址。 */
    private JsonNode readProbe(CloseableHttpClient probeClient, HttpHost host, String path) {
        if (!stopped) {
            try (var response = probeClient.execute(host, new HttpGet(path))) {
                int status = response.getStatusLine().getStatusCode();
                if (status == 200 && response.getEntity() != null) {
                    try (var content = response.getEntity().getContent()) {
                        JsonNode body = OBJECT_MAPPER.readTree(content);
                        if (body != null) {
                            return body;
                        }
                    }
                }
                LOGGER.debug("Elasticsearch 集群成员探测返回 HTTP {}，地址 {}", status, host);
            } catch (IOException e) {
                LOGGER.debug("Elasticsearch 集群成员探测失败，地址 {}", host, e);
            }
        }
        return OBJECT_MAPPER.missingNode();
    }
}
