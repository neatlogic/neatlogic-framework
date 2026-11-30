package neatlogic.framework.store.elasticsearch;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.apache.http.HttpHost;
import org.apache.http.impl.client.BasicCredentialsProvider;
import org.apache.http.ssl.SSLContexts;
import org.elasticsearch.client.Request;
import org.elasticsearch.client.RestClient;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

/** 使用本地 HTTP 节点验证在端口仍可用时，底层客户端也能按成员名单选址。 */
public class ElasticsearchClusterNodeSelectorTest {
    private TestNode nodeA;
    private TestNode nodeB;
    private ElasticsearchClusterNodeSelector selector;
    private RestClient client;

    /** 构造两个业务请求均返回成功的配置地址。 */
    @Before
    public void setUp() throws IOException {
        nodeA = new TestNode("node-a");
        nodeB = new TestNode("node-b");
        selector = new ElasticsearchClusterNodeSelector(List.of(nodeA.host, nodeB.host),
                SSLContexts.createDefault(), new BasicCredentialsProvider());
        client = RestClient.builder(nodeA.host, nodeB.host).setNodeSelector(selector).build();
    }

    /** 关闭测试使用的客户端和本地 HTTP 端口。 */
    @After
    public void tearDown() throws IOException {
        if (client != null) {
            client.close();
        }
        if (nodeA != null) {
            nodeA.server.stop(0);
        }
        if (nodeB != null) {
            nodeB.server.stop(0);
        }
    }

    /** 被隔离的节点仍然返回 HTTP 200，重新加入集群后才再次收到业务请求。 */
    @Test
    public void skipsDepartedNodeAndRestoresRejoinedNode() throws IOException {
        assertEquals(nodeA.host, request());
        excludeNodeA();
        assertEquals(nodeB.host, request());
        assertEquals(nodeB.host, request());

        nodeB.members = "{\"master_node\":\"node-b\",\"nodes\":{\"node-a\":{},\"node-b\":{}}}";
        refreshMembers();
        assertEquals(Set.of(nodeA.host, nodeB.host), Set.copyOf(List.of(request(), request())));
    }

    /** 权限失败或成员响应缺少主节点时，继续使用上一次确认的候选地址。 */
    @Test
    public void keepsLastSelectionWhenMembershipCannotBeVerified() throws IOException {
        excludeNodeA();
        nodeB.clusterStateStatus = 403;
        refreshMembers();
        assertEquals(nodeB.host, request());

        nodeB.clusterStateStatus = 200;
        nodeB.members = "{\"nodes\":{\"node-a\":{}}}";
        refreshMembers();
        assertEquals(nodeB.host, request());
    }

    /** 缺少探测权限时保持原有轮询，请求失败仍会触发底层故障转移。 */
    @Test
    public void preservesRestClientFailoverWhenProbeIsForbidden() throws IOException {
        nodeA.clusterStateStatus = 403;
        nodeB.clusterStateStatus = 403;
        refreshMembers();
        assertEquals(nodeA.host, request());
        assertEquals(nodeB.host, request());

        nodeA.businessStatus = 503;
        assertEquals(nodeB.host, request());
    }

    /** 仅剩的成员请求失败时，已确认离群的地址仍不会用来兜底。 */
    @Test
    public void doesNotRetryOnDepartedNodeWhenMemberFails() {
        excludeNodeA();
        nodeB.businessStatus = 503;
        assertThrows(IOException.class, this::request);
        assertThrows(IOException.class, this::request);
        assertEquals(0, nodeA.businessRequests);
        assertEquals(2, nodeB.businessRequests);
    }

    /** 成员名单和地址身份在变更窗口不一致时，仍能沿用原有轮询。 */
    @Test
    public void keepsConfiguredNodesWhenNoAddressMatchesTheMembershipSnapshot() throws IOException {
        nodeA.members = "{\"master_node\":\"replacement\",\"nodes\":{\"replacement\":{}}}";
        refreshMembers();
        assertEquals(Set.of(nodeA.host, nodeB.host), Set.copyOf(List.of(request(), request())));
    }

    /** 以仍在成员名单内的地址校验状态，隔离地址返回的过期状态不会改变路由。 */
    @Test
    public void ignoresMembershipStateFromAnAddressOutsideItsOwnSnapshot() throws IOException {
        nodeA.members = "{\"master_node\":\"node-b\",\"nodes\":{\"node-b\":{}}}";
        nodeB.members = "{\"master_node\":\"node-b\",\"nodes\":{\"node-a\":{},\"node-b\":{}}}";
        refreshMembers();
        assertEquals(Set.of(nodeA.host, nodeB.host), Set.copyOf(List.of(request(), request())));
    }

    /** 无法再次确认节点离群时，过期的排除记录不会继续拦截业务请求。 */
    @Test
    public void restoresOriginalRoutingAfterAnExclusionExpires() throws IOException {
        excludeNodeA();
        assertEquals(nodeB.host, request());
        selector.refresh(System.nanoTime() - TimeUnit.MINUTES.toNanos(2));

        nodeB.clusterStateStatus = 503;
        refreshMembers();
        assertEquals(Set.of(nodeA.host, nodeB.host), Set.copyOf(List.of(request(), request())));
    }

    /** 模拟节点失去主节点连接，另一端仍可返回有效的集群成员名单。 */
    private void excludeNodeA() {
        nodeA.clusterStateStatus = 503;
        nodeB.members = "{\"master_node\":\"node-b\",\"nodes\":{\"node-b\":{}}}";
        refreshMembers();
    }

    /** 执行一轮即时的成员检查。 */
    private void refreshMembers() {
        selector.refresh(System.nanoTime());
    }

    /** 通过真实 RestClient 返回实际处理本次业务请求的地址。 */
    private HttpHost request() throws IOException {
        return client.performRequest(new Request("GET", "/business")).getHost();
    }

    private static final class TestNode {
        private final HttpServer server;
        private final HttpHost host;
        private volatile int clusterStateStatus = 200;
        private volatile int businessStatus = 200;
        private volatile int businessRequests;
        private volatile String members = "{}";

        /** 为成员名单、本机节点 ID 和业务请求提供可独立控制的响应。 */
        private TestNode(String id) throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            host = new HttpHost("127.0.0.1", server.getAddress().getPort());
            server.createContext("/_cluster/state/master_node,nodes", exchange ->
                    send(exchange, clusterStateStatus, members));
            server.createContext("/_nodes/_local/http", exchange ->
                    send(exchange, 200, "{\"nodes\":{\"" + id + "\":{}}}"));
            server.createContext("/business", exchange -> {
                businessRequests++;
                send(exchange, businessStatus, "{}");
            });
            server.start();
        }

        /** 将测试用的 JSON 原样写入响应。 */
        private static void send(HttpExchange exchange, int status, String body) throws IOException {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            try (exchange) {
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        }
    }
}
