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

package neatlogic.framework.common.config;

import ch.qos.logback.core.util.FileSize;
import com.alibaba.nacos.api.config.ConfigService;
import com.alibaba.nacos.api.config.listener.Listener;
import com.alibaba.nacos.api.exception.NacosException;
import neatlogic.framework.asynchronization.threadlocal.TenantContext;
import neatlogic.framework.asynchronization.threadpool.CachedThreadPool;
import neatlogic.framework.common.RootConfiguration;
import neatlogic.framework.util.I18nUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.math.NumberUtils;
import org.reflections.Reflections;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.DependsOn;

import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.Executor;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@DependsOn({"i18nManager", "messageSourceAccessor"})
@RootConfiguration
public class Config {
    private static final Logger logger = LoggerFactory.getLogger(Config.class);
    private static final String SERVER_ID_FILE = "serverid.conf";
    private static final String SERVER_GROUP_FILE = "servergroup.conf";

    private static int REQUEST_BODY_MEMORY_THRESHOLD = 65536;// 请求体缓存转存磁盘的字节阈值
    private static long REQUEST_BODY_MAX_BYTES = 10L * 1024 * 1024;// 普通请求体大小上限
    private static long REQUEST_MULTIPART_MAX_BYTES = 1024L * 1024 * 1024;// multipart 请求总大小上限
    private static int REQUEST_MULTIPART_MEMORY_THRESHOLD = 40960;// 单个上传项转存磁盘的字节阈值
    private static long REQUEST_MULTIPART_FIELDS_MAX_BYTES = 10L * 1024 * 1024;// 普通表单字段累计大小上限
    private static int REQUEST_MULTIPART_PARTS_MAX = 128;// 文件及普通字段的总项数上限

    public static int SCHEDULE_SERVER_ID;
    private static String SCHEDULE_SERVER_GROUP;

    private static int SCHEDULE_SERVER_ID_CHECK_ENABLE;// 启用服务器ID检查，防止两台服务器ID相同
    //    public static String SERVER_HOST;
    public static final String RESPONSE_TYPE_JSON = "application/json;charset=UTF-8";

    private static String JWT_SECRET = "neatlogic#neatlogic$secret";
    private static String NEATLOGIC_HOME;
    //    private static Map<String, String> ES_CLUSTERS;
    private static String DB_HOST;
    private static Integer DB_PORT;
    private static String DB_URL;
    private static Integer DB_TRANSACTION_TIMEOUT;// 事务超时时间
    private static int DATASOURCE_CONNECT_TIMEOUT;//连接池连接超时时间
    private static Integer DATASOURCE_MAXIMUM_POOL_SIZE;//连接数
    private static Integer DATASOURCE_MAX_LIFETIME;//控制池中连接的最大生存期
    private static Integer DATASOURCE_MINIMUM_IDLE;//此属性控制 HikariCP尝试在池中维护的最小空闲连接数
    private static Integer DATASOURCE_VALIDATION_TIMEOUT;//此属性控制测试连接是否活跃的最长时间。此值必须小于 connectionTimeout
    private static Integer DATASOURCE_IDLE_TIMEOUT;//此属性控制允许连接在池中处于空闲状态的最长时间
    private static Long DATASOURCE_KEEPALIVE_TIME;//此属性控制允许连接在池中心跳时间，不能比DATASOURCE_MAX_LIFETIME大
    private static Integer DATASOURCE_EXCEPTION_AUDIT; // 开启数据库连接获取异常日志
    private static String DATA_HOME;// 存储文件路径
    private static String AUDIT_HOME;// 审计日志存储文件路径
    private static volatile int AUDIT_FILE_MAX_COUNT = 100;// 每个租户每种审计日志的滚动文件数量
    private static volatile String AUDIT_FILE_MAX_SIZE;// 单个审计日志文件的滚动阈值，默认30mb，最大1gb
    private static int SERVER_HEARTBEAT_RATE;// 心跳频率
    private static int SERVER_HEARTBEAT_THRESHOLD;// 心跳失败上限次数
    private static int MQ_SUBSCRIBE_RECONNECT_PERIOD;//MQ连接重试间隔
    private static String HOME_URL;// 前端服务器地址，例如：http://192.168.0.10:8099
    private static String MASTER_HOME_URL;// 前端租户管理服务器地址，例如：http://192.168.0.10:9099
    private static String BACK_END_URL;// 后端服务器地址，例如：http://192.168.0.25:8282/neatlogic
    private static String USER_EXPIRETIME; // 会话超时时间(分)
    private static int LOGIN_CAPTCHA_EXPIRED_TIME; //验证码超时时间(秒)
    private static int LOGIN_FAILED_TIMES_CAPTCHA; //设置需要验证码的登录错误次数

    private static String JMS_URL;
    private static String JMS_USER;
    private static String JMS_PASSWORD;

    private static String KAFKA_URL;


    private static String MOBILE_TEST_USER;//移动端测试用户
    private static Boolean MOBILE_IS_ONLINE;//是否启动移动端

    private static int NEW_MESSAGE_EXPIRED_DAY;
    private static int HISTORY_MESSAGE_EXPIRED_DAY;

    private static Boolean ENABLE_MAINTENANCE;//是否激活运维用户，是虚拟用户，用于只有在系统不存在用户，出厂时使用，可以新增用户、角色、分组和授权
    private static String MAINTENANCE;//运维用户，默认是 administrator
    private static String MAINTENANCE_PASSWORD;//运维用户密码
    private static Boolean ENABLE_INTERFACE_VERIFY;//是否激活接口参数校验
    private static Boolean ENABLE_NO_SECRET;//是否激活免密登录，用户只校验用户名，不校验密码以及用户token创建时间
    private static Boolean ENABLE_CONCURRENT_SESSION;//是否允许同个用户多浏览器同时登录
    private static Boolean ENABLE_VALID_LICENSE;//校验license
    private static Boolean ENABLE_GZIP; //是否激活数据库大字段压缩

    private static String PUBLIC_API_AUTH_USERNAME;//外部访问接口basic认证用户名
    private static String PUBLIC_API_AUTH_PASSWORD;//外部访问接口basic认证密码

    private static String RUNNER_CONTEXT;//runner地址

    //wechat
//    private static String WECHAT_CORP_ID;//企业Id（前往"我的企业"菜单获取）
//    private static String WECHAT_APP_SECRET;//应用的凭证密钥（前往"应用管理"找到目标应用获取）
//    private static String WECHAT_APP_AGENT_ID;//企业应用ID (前往"应用管理"找到目标应用获取）
    private static String WECHAT_ACCESS_TOKEN_URL;//获取企业微信token链接
    private static String WECHAT_USERINFO_URL;//获取企业微信user链接

    private static String WECHAT_SEND_MESSAGE_URL; //推送企业微信通知链接

    private static final String LICENSE_PK = "MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQDHfhFEod4K3VlDdF0zGFLeavGyokUt/Njczl/4yAwpOvTUNW0x3C4Uc49NjP3Vr8KYYbsXk7DKv+8hoENGfltSzepmPpX4Mu+iclUqyaLbLHoX+rB7SagjiekuG3B1/ADPLsuG6VFkC00yEFkMUmZhU5IVbTTTKEpCtH8bJxa1aQIDAQAB"; //license公钥

    private static String LICENSE; //license

    private static String DIRECT_URL;//登录失败默认跳转url

    private static String SSO_TICKET_KEY;//sso免登录，url中获取的ticket的参数名

    private static String LOGIN_AUTH_TYPE;//系统登录方式,默认是default，DB登录
    private static String LOGIN_AUTH_PASSWORD_ENCRYPT;//系统登录密码加密策略，默认是md5

    private static String LDAP_SERVER_URL;//ldap服务url

    private static String LDAP_USER_DN;//ldap userDn格式

    private static String FILE_HANDLER;//文件处理器

    private static boolean ENABLE_METHOD_TIMING_ASPECT;// 启动方法执行耗时日志

    private static int SQLRUNNER_QUERY_TIMEOUT; //sql执行超时时间(s)设置，目前就报表会用到

    // 缺省值在框架初始化前即生效；不可变集合和volatile保证Nacos刷新后查询线程可见。
    private static final String DEFAULT_REPORT_QUERY_TABLE_BLACKLIST = "api,cmdb_resourcecenter_account,codehub_agent,codehub_repository_service,codehub_sync_source,mail_server,mon_import_policy,tagent_account,user_password";
    private static volatile Set<String> REPORT_QUERY_TABLE_BLACKLIST = parseReportQueryBlacklist(DEFAULT_REPORT_QUERY_TABLE_BLACKLIST);

    private static int LICENSE_WILL_EXPIRED_NOTIFY_DAY;//license 即将超时提醒天数

    private static String CHANGELOG_JDBC_SOCKETTIME;//changelog jdbc 读取数据时间耗时限制

    private static String HEADER_RULE_PREFIX; //请求头规则，目前用于角色和执行器组规则

    private static Integer RUNNER_CONNECT_TIMEOUT;// runner请求的timeout时间（毫秒）
    private static Integer RUNNER_READ_TIMEOUT;// runner请求的读取timeout时间（毫秒）

    private static String AUTOEXEC_TOKEN;// autoexec用户的token

    public static String AUTOEXEC_TOKEN() {
        return AUTOEXEC_TOKEN;
    }


    static {
        NEATLOGIC_HOME = System.getenv("NEATLOGIC_HOME");
        if (StringUtils.isBlank(NEATLOGIC_HOME)) {
            NEATLOGIC_HOME = System.getProperty("neatlogichome");
            if (StringUtils.isBlank(NEATLOGIC_HOME)) {
                NEATLOGIC_HOME = "/app";
            }
        }

        if (StringUtils.isNotBlank(System.getProperty("enableNoSecret"))) {
            try {
                ENABLE_NO_SECRET = Boolean.valueOf(System.getProperty("enableNoSecret"));
            } catch (Exception ex) {
                ENABLE_NO_SECRET = false;
            }
        } else {
            ENABLE_NO_SECRET = false;
        }

        if (StringUtils.isNotBlank(System.getProperty("enableConcurrentSession"))) {
            try {
                ENABLE_CONCURRENT_SESSION = Boolean.valueOf(System.getProperty("enableConcurrentSession"));
            } catch (Exception ex) {
                ENABLE_CONCURRENT_SESSION = false;
            }
        } else {
            ENABLE_CONCURRENT_SESSION = false;
        }

        if (StringUtils.isNotBlank(System.getProperty("enableValidLicense"))) {
            try {
                ENABLE_VALID_LICENSE = Boolean.valueOf(System.getProperty("enableValidLicense"));
            } catch (Exception ex) {
                ENABLE_VALID_LICENSE = false;
            }
        } else {
            ENABLE_VALID_LICENSE = false;
        }

        if (StringUtils.isNotBlank(System.getProperty("enableInterfaceVerify"))) {
            try {
                ENABLE_INTERFACE_VERIFY = Boolean.valueOf(System.getProperty("enableInterfaceVerify"));
            } catch (Exception ex) {
                ENABLE_INTERFACE_VERIFY = false;
            }
        } else {
            ENABLE_INTERFACE_VERIFY = false;
        }

        if (StringUtils.isNotBlank(System.getProperty("enableMaintenance"))) {
            try {
                ENABLE_MAINTENANCE = Boolean.valueOf(System.getProperty("enableMaintenance"));
            } catch (Exception ex) {
                ENABLE_MAINTENANCE = false;
            }
        } else {
            ENABLE_MAINTENANCE = false;
        }

        System.setProperty("javax.xml.accessExternalDTD", "all");//解决mapper引入classpath：dtd问题

        if (StringUtils.isNotBlank(System.getProperty("changelogJdbcSocketTime"))) {
            try {
                CHANGELOG_JDBC_SOCKETTIME = System.getProperty("changelogJdbcSocketTime");
            } catch (Exception ex) {
                CHANGELOG_JDBC_SOCKETTIME = "300000";
            }
        } else {
            CHANGELOG_JDBC_SOCKETTIME = "300000";
        }

    }

    public static int SCHEDULE_SERVER_ID_CHECK_ENABLE() {
        return SCHEDULE_SERVER_ID_CHECK_ENABLE;
    }

    public static int REQUEST_BODY_MEMORY_THRESHOLD() {
        return REQUEST_BODY_MEMORY_THRESHOLD;
    }

    public static long REQUEST_BODY_MAX_BYTES() {
        return REQUEST_BODY_MAX_BYTES;
    }

    public static long REQUEST_MULTIPART_MAX_BYTES() {
        return REQUEST_MULTIPART_MAX_BYTES;
    }

    public static int REQUEST_MULTIPART_MEMORY_THRESHOLD() {
        return REQUEST_MULTIPART_MEMORY_THRESHOLD;
    }

    public static long REQUEST_MULTIPART_FIELDS_MAX_BYTES() {
        return REQUEST_MULTIPART_FIELDS_MAX_BYTES;
    }

    public static int REQUEST_MULTIPART_PARTS_MAX() {
        return REQUEST_MULTIPART_PARTS_MAX;
    }

    public static String SCHEDULE_SERVER_GROUP() {
        return SCHEDULE_SERVER_GROUP;
    }

    public static String NEATLOGIC_HOME() {
        return NEATLOGIC_HOME;
    }

    public static String JWT_SECRET() {
        return JWT_SECRET;
    }

    /*public static Map<String, String> ES_CLUSTERS() {
        return ES_CLUSTERS;
    }*/


    public static String DB_HOST() {
        return DB_HOST;
    }

    public static Integer DB_PORT() {
        return DB_PORT;
    }

    public static String DB_URL() {
        return DB_URL;
    }

    public static Integer DB_TRANSACTION_TIMEOUT() {// root-context.xml中使用了该变量
        return DB_TRANSACTION_TIMEOUT;
    }

    public static int DATASOURCE_CONNECT_TIMEOUT() {
        return DATASOURCE_CONNECT_TIMEOUT;
    }

    public static Integer DATASOURCE_MAXIMUN_POOL_SIZE() {
        return DATASOURCE_MAXIMUM_POOL_SIZE;
    }

    public static Long DATASOURCE_KEEPALIVE_TIME() {
        return DATASOURCE_KEEPALIVE_TIME;
    }

    public static Integer DATASOURCE_MAX_LIFETIME() {
        return DATASOURCE_MAX_LIFETIME;
    }

    public static Integer DATASOURCE_MINIMUM_IDLE() {
        return DATASOURCE_MINIMUM_IDLE;
    }

    public static Integer DATASOURCE_VALIDATION_TIMEOUT() {
        return DATASOURCE_VALIDATION_TIMEOUT;
    }

    public static Integer DATASOURCE_IDLE_TIMEOUT() {
        return DATASOURCE_IDLE_TIMEOUT;
    }

    public static Integer DATASOURCE_EXCEPTION_AUDIT() {
        return DATASOURCE_EXCEPTION_AUDIT;
    }

    public static String JMS_URL() {
        return JMS_URL;
    }

    public static String JMS_USER() {
        return JMS_USER;
    }

    public static String JMS_PASSWORD() {
        return JMS_PASSWORD;
    }


    public static String KAFKA_URL() {
        return KAFKA_URL;
    }

    public static String FILE_HANDLER() {
        return FILE_HANDLER;
    }

    public static String DATA_HOME() {
        if (!DATA_HOME.endsWith(File.separator)) {
            DATA_HOME += File.separator;
        }
        return DATA_HOME;
    }

    public static String AUDIT_HOME() {
        if (!AUDIT_HOME.endsWith(File.separator)) {
            AUDIT_HOME += File.separator;
        }
        return AUDIT_HOME;
    }

    /** 审计日志从编号 1 开始循环写入。 */
    public static int AUDIT_FILE_MAX_COUNT() {
        return AUDIT_FILE_MAX_COUNT;
    }

    /** 获取单个审计日志文件的滚动阈值。 */
    public static String AUDIT_FILE_MAX_SIZE() {
        return AUDIT_FILE_MAX_SIZE;
    }

    /** 独立校验审计日志配置，避免错误的文件大小中断其他配置项的加载。 */
    static void loadAuditFileConfig(Properties prop) {
        int count = NumberUtils.toInt(StringUtils.trim(prop.getProperty("audit.file.max.count")), 100);
        count = count > 0 ? count : 100;// 先校验数量，待大小校验完成后一起更新。
        // 审计日志单文件滚动阈值默认30mb，最大1gb，可用单位kb|mb|gb。
        String size = StringUtils.trimToNull(prop.getProperty("audit.file.max.size", "30mb"));
        if (size != null) {
            try {
                long fileSize = FileSize.valueOf(size).getSize();
                if (fileSize <= 0) {
                    size = null;
                } else if (fileSize > FileSize.valueOf("1gb").getSize()) {// 滚动阈值上限为1GB，降低审计日志读取位置超出Integer范围的风险
                    // 仅限制生效值，保留本地或 Nacos 中的原始配置。
                    logger.warn("audit.file.max.size 配置值 [{}] 超过最大限制1gb，使用1gb", size);
                    size = "1gb";
                }
            } catch (IllegalArgumentException e) {
                logger.warn("audit.file.max.size 格式无效，使用默认文件大小30mb，可用单位kb|mb|gb");
                size = null;
            }
        }
        // 成对更新审计日志文件数量和大小，避免轮转时读取到不同批次的配置。
        synchronized (Config.class) {
            AUDIT_FILE_MAX_COUNT = count;
            AUDIT_FILE_MAX_SIZE = StringUtils.defaultIfBlank(size, "30mb");
        }
    }

    public static int SERVER_HEARTBEAT_RATE() {
        return SERVER_HEARTBEAT_RATE;
    }

    public static int MQ_SUBSCRIBE_RECONNECT_PERIOD() {
        return MQ_SUBSCRIBE_RECONNECT_PERIOD;
    }

    public static int SERVER_HEARTBEAT_THRESHOLD() {
        return SERVER_HEARTBEAT_THRESHOLD;
    }

    public static String HOME_URL() {
        return HOME_URL;
    }

    public static String HOME_PAGE_URL() {
        return HOME_URL + (HOME_URL.endsWith("/") ? "" : "/") + TenantContext.get().getTenantUuid();
    }

    public static String MASTER_HOME_URL() {
        if (StringUtils.isNotBlank(MASTER_HOME_URL) && !MASTER_HOME_URL.endsWith("/")) {
            return MASTER_HOME_URL + "/";
        }
        return MASTER_HOME_URL;
    }

    public static String BACK_END_URL() {
        return BACK_END_URL;
    }

    public static int USER_EXPIRETIME() {
        return Integer.parseInt(USER_EXPIRETIME);
    }

    public static int LOGIN_CAPTCHA_EXPIRED_TIME() {
        return LOGIN_CAPTCHA_EXPIRED_TIME;
    }

    public static int LOGIN_FAILED_TIMES_CAPTCHA() {
        return LOGIN_FAILED_TIMES_CAPTCHA;
    }


    public static String MOBILE_TEST_USER() {
        return MOBILE_TEST_USER;
    }

    public static Boolean MOBILE_IS_ONLINE() {
        return MOBILE_IS_ONLINE;
    }

    public static boolean ENABLE_INTERFACE_VERIFY() {
        return ENABLE_INTERFACE_VERIFY;
    }

    public static boolean ENABLE_MAINTENANCE() {
        return ENABLE_MAINTENANCE;
    }

    public static boolean ENABLE_NO_SECRET() {
        return ENABLE_NO_SECRET;
    }

    public static boolean ENABLE_CONCURRENT_SESSION() {
        return ENABLE_CONCURRENT_SESSION;
    }

    public static boolean ENABLE_VALID_LICENSE() {
        return ENABLE_VALID_LICENSE;
    }

    public static boolean ENABLE_GZIP() {
        return ENABLE_GZIP;
    }

    public static String PUBLIC_API_AUTH_USERNAME() {
        return PUBLIC_API_AUTH_USERNAME;
    }

    public static String PUBLIC_API_AUTH_PASSWORD() {
        return PUBLIC_API_AUTH_PASSWORD;
    }

    public static String RUNNER_CONTEXT() {
        return RUNNER_CONTEXT;
    }

    public static int NEW_MESSAGE_EXPIRED_DAY() {
        return NEW_MESSAGE_EXPIRED_DAY;
    }

    public static int HISTORY_MESSAGE_EXPIRED_DAY() {
        return HISTORY_MESSAGE_EXPIRED_DAY;
    }

    public static String WECHAT_ACCESS_TOKEN_URL() {
        return WECHAT_ACCESS_TOKEN_URL;
    }

    public static String WECHAT_USERINFO_URL() {
        return WECHAT_USERINFO_URL;
    }

//    public static String WECHAT_CORP_ID() {
//        return WECHAT_CORP_ID;
//    }
//
//    public static String WECHAT_APP_SECRET() {
//        return WECHAT_APP_SECRET;
//    }
//
//    public static String WECHAT_APP_AGENT_ID() {
//        return WECHAT_APP_AGENT_ID;
//    }

    public static String WECHAT_SEND_MESSAGE_URL() {
        return WECHAT_SEND_MESSAGE_URL;
    }

    public static String LICENSE_PK() {
        return LICENSE_PK;
    }

    public static String LICENSE() {
        return LICENSE;
    }

    public static String MAINTENANCE() {
        return MAINTENANCE;
    }

    public static String MAINTENANCE_PASSWORD() {
        return MAINTENANCE_PASSWORD;
    }

    public static String DIRECT_URL() {
        return DIRECT_URL;
    }

    public static String SSO_TICKET_KEY() {
        return SSO_TICKET_KEY;
    }

    public static String LOGIN_AUTH_TYPE() {
        return LOGIN_AUTH_TYPE;
    }

    public static String LOGIN_AUTH_PASSWORD_ENCRYPT() {
        return LOGIN_AUTH_PASSWORD_ENCRYPT;
    }

    public static String LDAP_SERVER_URL() {
        return LDAP_SERVER_URL;
    }

    public static String LDAP_USER_DN() {
        return LDAP_USER_DN;
    }

    public static boolean ENABLE_METHOD_TIMING_ASPECT() {
        return ENABLE_METHOD_TIMING_ASPECT;
    }

    public static Integer SQLRUNNER_QUERY_TIMEOUT() {
        return SQLRUNNER_QUERY_TIMEOUT;
    }

    /** 报表禁止访问的表名，支持库名.表名，返回只读集合。 */
    public static Set<String> REPORT_QUERY_TABLE_BLACKLIST() {
        return REPORT_QUERY_TABLE_BLACKLIST;
    }

    /** 缺少配置使用默认值，显式空值生成空集合，可单独关闭某一类黑名单。 */
    static void loadReportQueryBlacklist(Properties prop) {
        REPORT_QUERY_TABLE_BLACKLIST = parseReportQueryBlacklist(prop.getProperty("report.query.table.blacklist", DEFAULT_REPORT_QUERY_TABLE_BLACKLIST));
    }

    private static Set<String> parseReportQueryBlacklist(String value) {
        Set<String> result = new LinkedHashSet<>();
        for (String item : value.split(",")) {
            String tableName = item.trim();
            if (tableName.startsWith("`")) {
                tableName = tableName.substring(1);
            }
            if (tableName.endsWith("`")) {
                tableName = tableName.substring(0, tableName.length() - 1);
            }
            if (!tableName.isEmpty()) {
                result.add(tableName.toLowerCase(Locale.ROOT));
            }
        }
        return Collections.unmodifiableSet(result);
    }

    public static Integer LICENSE_WILL_EXPIRED_NOTIFY_DAY() {
        return LICENSE_WILL_EXPIRED_NOTIFY_DAY;
    }

    public static String CHANGELOG_JDBC_SOCKETTIME() {
        return CHANGELOG_JDBC_SOCKETTIME;
    }

    public static String HEADER_RULE_PREFIX() {
        return HEADER_RULE_PREFIX;
    }

    public static Integer RUNNER_CONNECT_TIMEOUT() {
        return RUNNER_CONNECT_TIMEOUT;
    }

    public static Integer RUNNER_READ_TIMEOUT() {
        return RUNNER_READ_TIMEOUT;
    }

    public static Properties properties = new Properties();

    private void initConfigFile() {
        //本地开发测试多节点
        if (StringUtils.isNotBlank(System.getProperty("serverId"))) {
            try {
                SCHEDULE_SERVER_ID = Integer.parseInt(System.getProperty("serverId"));
            } catch (Exception ex) {
                SCHEDULE_SERVER_ID = 9999;
            }
        } else {
            try {
                StringBuilder sid = new StringBuilder(StringUtils.EMPTY);
                BufferedReader br;
                try (InputStream is = Config.class.getClassLoader().getResourceAsStream(SERVER_ID_FILE);) {
                    if (is != null) {
                        try (InputStreamReader in = new InputStreamReader(is, StandardCharsets.UTF_8);) {
                            br = new BufferedReader(in);
                            String inLine = "";
                            while ((inLine = br.readLine()) != null) {
                                sid.append(inLine);
                            }
                        }
                    } else {
                        String classpath = System.getenv("CLASSPATH");
                        String[] split = classpath.split(":");
                        System.out.println("配置文件目录：" + split[0]);
                        File file = new File(split[0] + File.separator + SERVER_ID_FILE);
                        if (!file.getParentFile().exists()) {
                            file.getParentFile().mkdirs();
                        }
                        file.createNewFile();
                        try (FileWriter fw = new FileWriter(file)) {
                            Random random = new Random();
                            int i = random.nextInt();
                            if (i < 0) {
                                i = Math.abs(i);
                            }
                            sid.append(i);
                            fw.write(sid.toString());
                            fw.flush();
                        } catch (Exception e) {
                            logger.error(e.getMessage(), e);
                        }
                    }
                } catch (Exception e) {
                    // logger.error(e.getMessage(), e);
                }
                SCHEDULE_SERVER_ID = Integer.parseInt(sid.toString());
            } catch (Exception ex) {
                logger.error("【缺少服务唯一标识】请在classpath所在目录创建文件：" + SERVER_ID_FILE + "，并填入一个正整数，正常启动后不要随意修改此数字，如果采用多活方式部署，唯一标识不能重复。");
                System.out.println("【缺少服务唯一标识】请在classpath所在目录创建文件：" + SERVER_ID_FILE + "，并填入一个正整数，正常启动后不要随意修改此数字，如果采用多活方式部署，唯一标识不能重复。");
                throw ex;
            }
        }
        if (StringUtils.isNotBlank(System.getProperty("serverGroup"))) {
            SCHEDULE_SERVER_GROUP = System.getProperty("serverGroup").trim();
        } else {
            String serverGroup = readResourceContent(SERVER_GROUP_FILE);
            if (StringUtils.isNotBlank(serverGroup)) {
                SCHEDULE_SERVER_GROUP = serverGroup.trim();
            }
        }
    }

    private String readResourceContent(String resourceName) {
        StringBuilder content = new StringBuilder(StringUtils.EMPTY);
        try (InputStream is = Config.class.getClassLoader().getResourceAsStream(resourceName)) {
            if (is != null) {
                try (InputStreamReader in = new InputStreamReader(is, StandardCharsets.UTF_8);
                     BufferedReader br = new BufferedReader(in)) {
                    String inLine;
                    while ((inLine = br.readLine()) != null) {
                        content.append(inLine);
                    }
                }
            }
        } catch (Exception e) {
            // Optional local grouping config; default group is used when the file does not exist.
        }
        return content.toString();
    }

    @PostConstruct
    public void init() {
        initConfigFile();
        loadLocalOrNacosProperties(LocalConfig.getProperties());
//        try {
//            Properties prop = LocalConfig.getProperties();
//            if (Objects.equals(LocalConfig.getConfigSource(), LocalConfig.ConfigSource.NACOS)) {
//                ConfigService configService = NacosConfigServiceHolder.getInstance();
//                configService.addListener("config", "neatlogic.framework", new Listener() {
//                    @Override
//                    public void receiveConfigInfo(String configInfo) {
//                        Properties properties = new Properties();
//                        try {
//                            properties.load(new InputStreamReader(new ByteArrayInputStream(configInfo.getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8));
//                        } catch (IOException e) {
//                            logger.error(e.getMessage(), e);
//                        }
//                        System.out.printf("serverId:%s,%s%n", SCHEDULE_SERVER_ID, I18nUtils.getStaticMessage("config.receiveconfiginfo"));
//                        LocalConfig.setProperties(properties);
//                        loadLocalOrNacosProperties(properties);
//                    }
//
//                    @Override
//                    public Executor getExecutor() {
//                        return null;
//                    }
//                });
//            }
//            loadLocalOrNacosProperties(prop);
//        } catch (NacosException e) {
//            logger.error(e.getMessage(), e);
//        }
    }

    /** 释放应用运行时的异步线程。 */
    @PreDestroy
    public void destroyRuntime() {
        CachedThreadPool.shutdown();
    }

    /** 加载本地或 Nacos 配置，统一使用各配置项的默认值和异常处理。 */
    public static void loadLocalOrNacosProperties(Properties prop) {
        try {
            loadReportQueryBlacklist(prop);
            loadAuditFileConfig(prop);// 加载审计日志文件数量和单文件大小
            REQUEST_BODY_MEMORY_THRESHOLD = Integer.parseInt(prop.getProperty("request.body.memory.threshold", "65536"));
            REQUEST_BODY_MAX_BYTES = Long.parseLong(prop.getProperty("request.body.max.bytes", "10485760"));
            REQUEST_MULTIPART_MAX_BYTES = Long.parseLong(prop.getProperty("request.multipart.max.bytes", "1073741824"));
            REQUEST_MULTIPART_MEMORY_THRESHOLD = Integer.parseInt(prop.getProperty("request.multipart.memory.threshold", "40960"));
            REQUEST_MULTIPART_FIELDS_MAX_BYTES = Long.parseLong(prop.getProperty("request.multipart.fields.max.bytes", "10485760"));
            REQUEST_MULTIPART_PARTS_MAX = Integer.parseInt(prop.getProperty("request.multipart.parts.max", "128"));
            SCHEDULE_SERVER_ID_CHECK_ENABLE = Integer.parseInt(prop.getProperty("schedule.serverid.check.enable", "1"));
            DATA_HOME = prop.getProperty("data.home", "/app/data");
            AUDIT_HOME = prop.getProperty("audit.home", "/app/logs/audit");
            SERVER_HEARTBEAT_RATE = Integer.parseInt(prop.getProperty("heartbeat.rate", "60"));
            SERVER_HEARTBEAT_THRESHOLD = Integer.parseInt(prop.getProperty("heartbeat.threshold", "3"));
            MQ_SUBSCRIBE_RECONNECT_PERIOD = Integer.parseInt(prop.getProperty("mq.subscribe.reconnect.period", "60"));
            HOME_URL = prop.getProperty("home.url");
            MASTER_HOME_URL = prop.getProperty("master.home.url");
            BACK_END_URL = prop.getProperty("back.end.url", "http://127.0.0.1:8282/");
            USER_EXPIRETIME = prop.getProperty("user.expiretime", "60");
            LOGIN_CAPTCHA_EXPIRED_TIME = Integer.parseInt(prop.getProperty("login.captcha.expired.time", "60"));
            LOGIN_FAILED_TIMES_CAPTCHA = Integer.parseInt(prop.getProperty("login.failed.times.captcha", "3"));
            DB_TRANSACTION_TIMEOUT = Integer.parseInt(prop.getProperty("db.transaction.timeout", "180"));
            DATASOURCE_CONNECT_TIMEOUT = Integer.parseInt(prop.getProperty("datasource.connect.timeout", "5000"));
            DATASOURCE_MAXIMUM_POOL_SIZE = Integer.parseInt(prop.getProperty("datasource.maximum.pool.size", "250"));
            DATASOURCE_KEEPALIVE_TIME = Long.parseLong(prop.getProperty("datasource.keepalive.time", "180000"));// 3分钟
            DATASOURCE_MAX_LIFETIME = Integer.parseInt(prop.getProperty("datasource.max.lifetime", "1800000"));// 30分钟
            DATASOURCE_MINIMUM_IDLE = Integer.parseInt(prop.getProperty("datasource.minimum.idle", "20"));
            DATASOURCE_VALIDATION_TIMEOUT = Integer.parseInt(prop.getProperty("datasource.validation.timeout", "5000"));
            DATASOURCE_IDLE_TIMEOUT = Integer.parseInt(prop.getProperty("datasource.idle.timeout", "600000"));// 10分钟
            DATASOURCE_EXCEPTION_AUDIT = Integer.parseInt(prop.getProperty("datasource.exception.audit", "1"));
            DB_URL = prop.getProperty("db.url");
            DB_HOST = prop.getProperty("db.host", "localhost");
            DB_PORT = Integer.parseInt(prop.getProperty("db.port", "3306"));

            JMS_URL = prop.getProperty("jms.url"/*, "tcp://localhost:61616"*/);
            JMS_USER = prop.getProperty("jms.user");
            JMS_PASSWORD = prop.getProperty("jms.password");

            KAFKA_URL = prop.getProperty("kafka.url"/*, "localhost:9092"*/);

            FILE_HANDLER = prop.getProperty("file.handler", "FILE");

            MOBILE_TEST_USER = prop.getProperty("mobile.test.user");
            MOBILE_IS_ONLINE = Boolean.parseBoolean(prop.getProperty("mobile.is.online", "false"));
            NEW_MESSAGE_EXPIRED_DAY = Integer.parseInt(prop.getProperty("new.message.expired.day", "7"));
            HISTORY_MESSAGE_EXPIRED_DAY = Integer.parseInt(prop.getProperty("history.message.expired.day", "15"));
            SQLRUNNER_QUERY_TIMEOUT = Integer.parseInt(prop.getProperty("sqlrunner.query.timeout", "30"));
            ENABLE_GZIP = Boolean.parseBoolean(prop.getProperty("gzip.enable", "true"));
            PUBLIC_API_AUTH_USERNAME = prop.getProperty("public.api.auth.username", "neatlogic");
            PUBLIC_API_AUTH_PASSWORD = prop.getProperty("public.api.auth.password", "x15wDEzSbBL6tV1W");
            RUNNER_CONTEXT = prop.getProperty("runner.context", "/autoexecrunner");

            WECHAT_ACCESS_TOKEN_URL = prop.getProperty("wechat.access.token.url", "https://qyapi.weixin.qq.com/cgi-bin/gettoken?corpid=CorpID&corpsecret=SECRET");
            WECHAT_USERINFO_URL = prop.getProperty("wechat.userinfo.url", "https://qyapi.weixin.qq.com/cgi-bin/user/getuserinfo?access_token=ACCESS_TOKEN&code=CODE&agentid=AGENTID");
            WECHAT_SEND_MESSAGE_URL = prop.getProperty("wechat.send.message.url", "https://qyapi.weixin.qq.com/cgi-bin/message/send?access_token=ACCESS_TOKEN");
//            WECHAT_CORP_ID = prop.getProperty("wechat.corp.id");
//            WECHAT_APP_SECRET = prop.getProperty("wechat.app.secret");
//            WECHAT_APP_AGENT_ID = prop.getProperty("wechat.app.agent.id");

            //LICENSE_PK = prop.getProperty("license.pk");
            LICENSE = prop.getProperty("license");
            MAINTENANCE = prop.getProperty("maintenance", "administrator");
            MAINTENANCE_PASSWORD = prop.getProperty("maintenance.password");

            DIRECT_URL = prop.getProperty("direct.url");
            SSO_TICKET_KEY = prop.getProperty("sso.ticket.key");

            LOGIN_AUTH_TYPE = prop.getProperty("login.auth.type");
            LOGIN_AUTH_PASSWORD_ENCRYPT = prop.getProperty("login.auth.password.encrypt", "md5");

            LDAP_SERVER_URL = prop.getProperty("ldap.server.url", "");
            LDAP_USER_DN = prop.getProperty("ldap.user.dn", "");

            ENABLE_METHOD_TIMING_ASPECT = Boolean.parseBoolean(prop.getProperty("enable.method.timing.aspect", "false"));
            LICENSE_WILL_EXPIRED_NOTIFY_DAY = Integer.parseInt(prop.getProperty("license.will.expired.notify.day", "30"));

            JWT_SECRET = prop.getProperty("jwt.secret");
            HEADER_RULE_PREFIX = prop.getProperty("header.rule.prefix", "neatlogic-rule-");
            RUNNER_CONNECT_TIMEOUT = Integer.valueOf(prop.getProperty("runner.connect.timeout", "5000"));
            RUNNER_READ_TIMEOUT = Integer.valueOf(prop.getProperty("runner.read.timeout", "15000"));
            if (StringUtils.isBlank(JWT_SECRET)) {
                System.out.println(I18nUtils.getStaticMessage("nfcc.config.loadnacosproperties.jwtsecret"));
                logger.error(I18nUtils.getStaticMessage("nfcc.config.loadnacosproperties.jwtsecret"));
                System.exit(1);
            }
            AUTOEXEC_TOKEN = prop.getProperty("autoexec.token");
            if (StringUtils.isBlank(AUTOEXEC_TOKEN)) {
                System.out.println(I18nUtils.getStaticMessage("nmac.autoexecconfig.loadconfig.autoexectoken"));
                logger.error(I18nUtils.getStaticMessage("nmac.autoexecconfig.loadconfig.autoexectoken"));
                System.exit(1);
            }

            CachedThreadPool.refreshCapacity(prop);

            //处理其他配置
            Reflections reflections = new Reflections("neatlogic");
            Set<Class<? extends IConfigListener>> listeners = reflections.getSubTypesOf(IConfigListener.class);
            for (Class<? extends IConfigListener> c : listeners) {
                IConfigListener handler;
                try {
                    handler = c.newInstance();
                    handler.loadConfig(prop);
                } catch (InstantiationException | IllegalAccessException e) {
                    e.printStackTrace();
                }
            }
            properties = prop;
        } catch (Exception e) {
            logger.error(e.getMessage(), e);
        }
    }

    public static Properties getProperties() {
        return properties;
    }


    private static String getProperty(String configFile, String keyName, String defaultValue, boolean isRequired) {
        String value = null;
        Properties pro = new Properties();
        try (InputStream is = Config.class.getClassLoader().getResourceAsStream(configFile)) {
            pro.load(is);
            value = pro.getProperty(keyName, defaultValue);
            if (value != null) {
                value = value.trim();
            }
        } catch (Exception e) {
            // logger.error(e.getMessage(), e);
        }
        if (value == null && isRequired) {
            throw new RuntimeException(String.format("%s is not exist", keyName));
        }
        return value;
    }

    public static String getConfigProperty(String key, String defaultValue) {
        return properties.getProperty(key, defaultValue);
    }

    public static String getConfigProperty(String key) {
        return properties.getProperty(key);
    }

    public static String getProperty(String configFile, String keyName) {
        return getProperty(configFile, keyName, "", false);
    }

    public static String getProperty(String configFile, String keyName, boolean isRequired) {
        return getProperty(configFile, keyName, null, isRequired);
    }

}
