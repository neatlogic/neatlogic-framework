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

import com.alibaba.nacos.api.config.ConfigService;
import com.alibaba.nacos.api.config.listener.Listener;
import neatlogic.framework.common.util.RC4Util;
import neatlogic.framework.util.I18nUtils;
import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.EnvironmentAware;
import org.springframework.core.PriorityOrdered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Environment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;

import java.io.*;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.concurrent.Executor;

public class LocalConfig implements BeanFactoryPostProcessor, EnvironmentAware, PriorityOrdered {
    static Logger logger = LoggerFactory.getLogger(LocalConfig.class);

    private static volatile Properties PROPERTIES;

    private static final String CONFIG_FILE = "config.properties";

    private static ConfigSource configSource;

    public static ConfigSource getConfigSource() {
        return configSource;
    }

    private ConfigurableEnvironment environment;

    public static final Map<String, Object> dbConfigMap = new HashMap<>();

    private static final Map<ConfigSource, String> configInfoMap = new HashMap<>();

    private static boolean listenerRegistered = false;

    private static final Listener NACOS_LISTENER = new Listener() {
        @Override
        public void receiveConfigInfo(String configInfo) {
            if (StringUtils.isBlank(configInfo)) {
                logger.error(I18nUtils.getStaticMessage("nfcc.localconfig.receiveconfiginfo"));
                return;
            }
            if (Objects.equals(configSource, ConfigSource.NACOS)) {
                Properties properties = new Properties();
                try {
                    String newConfigInfo = handlePasswordEncrypt(configInfo);
                    properties.load(new StringReader(newConfigInfo));
                    validateProperties(properties);
                    System.out.printf("serverId:%s,%s%n", Config.SCHEDULE_SERVER_ID, I18nUtils.getStaticMessage("config.receiveconfiginfo"));
                    Config.loadLocalOrNacosProperties(properties);
                    configInfoMap.put(ConfigSource.NACOS, newConfigInfo);
                    setProperties(properties);
                } catch (Exception e) {
                    logger.error(e.getMessage(), e);
                }
            }
        }

        @Override
        public Executor getExecutor() {
            return null;
        }
    };

    private static synchronized void registerNacosListener() {
        if (listenerRegistered) {
            return;
        }
        if (Objects.equals(configSource, ConfigSource.NACOS)) {
            try {
                ConfigService configService = NacosConfigServiceHolder.getInstance();
                configService.addListener(
                        "config",
                        "neatlogic.framework",
                        NACOS_LISTENER
                );
                listenerRegistered = true;
            } catch (Exception e) {
                logger.error(I18nUtils.getStaticMessage("nfcc.localconfig.registernacoslistener", String.valueOf(e.getMessage())), e);
            }
        }
    }

    private static void validateProperties(Properties properties) {
        if (StringUtils.isBlank(properties.getProperty("jwt.secret"))) {
            throw new IllegalArgumentException(I18nUtils.getStaticMessage("nfcc.localconfig.validateproperties.jwtsecret"));
        }

        if (StringUtils.isBlank(properties.getProperty("autoexec.token"))) {
            throw new IllegalArgumentException(I18nUtils.getStaticMessage("nfcc.localconfig.validateproperties.autoexectoken"));
        }
    }

    public static String getConfigInfo(ConfigSource configSource) {
        return configInfoMap.get(configSource);
    }

    public static Properties getProperties() {
        Properties p = PROPERTIES;
        if (p == null) {
            return new Properties();
        }
        Properties copy = new Properties();
        copy.putAll(p);
        return copy;
    }

    static void setProperties(Properties properties) {
        Properties copy = new Properties();
        copy.putAll(properties);
        PROPERTIES = copy;
    }

    public enum ConfigSource {

        NACOS("nacos"),
        LOCAL(CONFIG_FILE);

        private final String sourceName;

        ConfigSource(String sourceName) {
            this.sourceName = sourceName;
        }

        public String getSourceName() {
            return sourceName;
        }
    }

    /**
     * 、
     * 更新本地config.properties属性值
     *
     * @param filePath 配置路径
     * @param key      属性key
     * @param newValue 属性新值
     * @throws IOException 异常
     */
    public static void updatePropertyLocal(String filePath, String key, String newValue) throws IOException {
        File file = new File(filePath);
        StringBuilder updatedContent = new StringBuilder();

        // 逐行读取文件内容
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(Files.newInputStream(file.toPath()), StandardCharsets.UTF_8))) {
            String line;
            boolean keyUpdated = false;

            while ((line = reader.readLine()) != null) {
                String[] parts = line.split("=");
                if (parts.length == 2 && Objects.equals(parts[0].trim(), key)) {
                    // 替换目标属性值
                    updatedContent.append(key).append("=").append(newValue).append("\n");
                    keyUpdated = true;
                } else {
                    // 保留其他行
                    updatedContent.append(line).append("\n");
                }

            }

            if (!keyUpdated) {
                System.out.println("Key not found: " + key);
            } else {
                // 写回文件
                try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(Files.newOutputStream(file.toPath()), StandardCharsets.UTF_8))) {
                    writer.write(updatedContent.toString());
                }
            }
        }

    }

    private static String handlePasswordEncrypt(String configInfo) {
        try {
            Properties prop = new Properties();
            prop.load(new StringReader(configInfo));
            //加密dbPassword
            String dbPassword = prop.getProperty("db.password");
            if (StringUtils.isNotBlank(dbPassword) && !RC4Util.isEncrypt(dbPassword)) {
                validateProperties(prop);
                String dbPasswordChipper = RC4Util.encrypt(dbPassword);
                String updatedConfig = configInfo.replaceAll("(?m)^[\\t ]*db\\.password[\\t ]*=[\\t ]*[^\\r\\n]*$", "db.password=" + dbPasswordChipper);
                boolean isPublishOk = false;
                if (Objects.equals(configSource, ConfigSource.NACOS)) {
                    ConfigService configService = NacosConfigServiceHolder.getInstance();
                    isPublishOk = configService.publishConfig("config", "neatlogic.framework", updatedConfig);
                } else if (Objects.equals(configSource, ConfigSource.LOCAL)) {
                    // 保存到文件
                    URL resource = LocalConfig.class.getClassLoader().getResource(CONFIG_FILE);
                    Path targetPath = Paths.get(resource.toURI());
                    Path tempFile = Files.createTempFile(targetPath.getParent(), "config.properties" , ".tmp");//  + System.currentTimeMillis()
                    // 写回文件
                    try {
                        try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(Files.newOutputStream(tempFile), StandardCharsets.UTF_8))) {
                            writer.write(updatedConfig);
                        }
                        Files.move(tempFile, targetPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                    } finally {
                        try {
                            Files.deleteIfExists(tempFile);
                        } catch (IOException e) {
                            logger.warn(e.getMessage(), e);
                        }
                    }
                    isPublishOk = true;
                }
                if (isPublishOk) {
                    System.out.println(I18nUtils.getStaticMessage("nfcc.localconfig.handlepasswordencrypt.success"));
                } else {
                    System.out.println(I18nUtils.getStaticMessage("nfcc.localconfig.handlepasswordencrypt.failure"));
                }
                return updatedConfig;
            }
        } catch (Exception e) {
            logger.error(e.getMessage(), e);
        }
        return configInfo;
    }

    public static String getConfigFileContent() throws IOException {
        try (InputStream inputStream = LocalConfig.class.getClassLoader().getResourceAsStream(CONFIG_FILE)) {
            if (inputStream != null) {
                return IOUtils.toString(inputStream, StandardCharsets.UTF_8);
            }
        }
        return null;
    }

    public static void loadLocalConfigProperties() throws IOException {
        String configInfo = getConfigFileContent();
        if (configInfo == null) {
            throw new FileNotFoundException(I18nUtils.getStaticMessage("nfcc.localconfig.loadlocalconfigproperties.notfound"));
        }
        if (StringUtils.isBlank(configInfo)) {
            throw new IllegalArgumentException(I18nUtils.getStaticMessage("nfcc.localconfig.loadlocalconfigproperties.empty"));
        }
        if (Objects.equals(configInfoMap.get(ConfigSource.LOCAL), configInfo)) {
            throw new IllegalArgumentException(I18nUtils.getStaticMessage("nfcc.localconfig.loadlocalconfigproperties.unchanged"));
        }
        String newConfigInfo = handlePasswordEncrypt(configInfo);
        Properties prop = new Properties();
        prop.load(new StringReader(newConfigInfo));
        System.out.println("⚡" + I18nUtils.getStaticMessage("common.startloadconfig", ConfigSource.LOCAL.getSourceName()));
        validateProperties(prop);
        Config.loadLocalOrNacosProperties(prop);
        configInfoMap.put(ConfigSource.LOCAL, newConfigInfo);
        setProperties(prop);
    }

    /**
     *
     * 获取配置入口
     *
     */
    private static Properties loadProperties() throws Exception {
        String configInfo = null;
        Properties prop = new Properties();
        Properties properties = new Properties();
        String serverAddr = System.getProperty("nacos.home");
        String namespace = System.getProperty("nacos.namespace");
        if (StringUtils.isNotBlank(serverAddr) && StringUtils.isNotBlank(namespace)) {
            properties.put("serverAddr", System.getProperty("nacos.home"));
            properties.put("namespace", System.getProperty("nacos.namespace"));
            ConfigService configService = NacosConfigServiceHolder.getInstance(properties);
            configInfo = configService.getConfig("config", "neatlogic.framework", 3000);
            if (StringUtils.isNotBlank(configInfo)) {
                configSource = ConfigSource.NACOS;
                System.out.println("⚡" + I18nUtils.getStaticMessage("common.startloadconfig", String.format("%s:%s %s", ConfigSource.NACOS.getSourceName(), System.getProperty("nacos.home"), System.getProperty("nacos.namespace"))));
                try {
                    String newConfigInfo = handlePasswordEncrypt(configInfo);
                    prop.load(new StringReader(newConfigInfo));
                    validateProperties(prop);
                    configInfoMap.put(ConfigSource.NACOS, newConfigInfo);
                } catch (Exception e) {
                    logger.error(e.getMessage(), e);
                    System.exit(1);
                }
                setProperties(prop);
                registerNacosListener();
                return prop;
            }
        }
        // 如果从nacos中读不出配置，则使用本地配置文件配置
        if (StringUtils.isBlank(configInfo)) {
            configInfo = getConfigFileContent();
            if (configInfo == null) {
                System.out.println("ERROR: " + I18nUtils.getStaticMessage("nfe.confignotfoundexception.confignotfoundexception"));
                System.exit(1);
            }
            configSource = ConfigSource.LOCAL;
            System.out.println("⚡" + I18nUtils.getStaticMessage("common.startloadconfig", ConfigSource.LOCAL.getSourceName()));
            try {
                String newConfigInfo = handlePasswordEncrypt(configInfo);
                prop.load(new StringReader(newConfigInfo));
                validateProperties(prop);
                configInfoMap.put(ConfigSource.LOCAL, newConfigInfo);
            } catch (Exception e) {
                logger.error(e.getMessage(), e);
                System.exit(1);
            }
            setProperties(prop);
        }
        return prop;
    }

    static {
        try {
            Properties prop = loadProperties();
            dbConfigMap.put("db.driverClassName", prop.getProperty("db.driverClassName", "com.mysql.cj.jdbc.Driver"));
            dbConfigMap.put("db.url", prop.getProperty("db.url", "jdbc:mysql://localhost:3306/neatlogic?characterEncoding=UTF-8&jdbcCompliantTruncation=false"));
            dbConfigMap.put("db.username", prop.getProperty("db.username", "username"));
            String dbPassword = prop.getProperty("db.password", "password");
            dbConfigMap.put("db.password", RC4Util.decrypt(dbPassword));
            dbConfigMap.put("db.transaction.timeout", prop.getProperty("db.transaction.timeout", "-1"));

            Integer datasourceConnectTimeout = Integer.parseInt(prop.getProperty("datasource.connect.timeout", "5000"));
            Integer datasourceMaximumPoolSize = Integer.parseInt(prop.getProperty("datasource.maximum.pool.size", "20"));
            Long datasourceKeepaliveTime = Long.parseLong(prop.getProperty("datasource.keepalive.time", "180000"));
            Integer datasourceMaxLifetime = Integer.parseInt(prop.getProperty("datasource.max.lifetime", "1800000"));
            Integer datasourceMinimumIdle = Integer.parseInt(prop.getProperty("datasource.minimum.idle", "20"));
            Integer datasourceValidationTimeout = Integer.parseInt(prop.getProperty("datasource.validation.timeout", "5000"));
            Integer datasourceIdleTimeout = Integer.parseInt(prop.getProperty("datasource.idle.timeout", "600000"));
            Integer datasourceLeakDetectionThreshold = Integer.parseInt(prop.getProperty("datasource.leakDetectionThreshold", "10000"));
            dbConfigMap.put("datasource.connect.timeout", datasourceConnectTimeout);
            dbConfigMap.put("datasource.maximum.pool.size", datasourceMaximumPoolSize);
            dbConfigMap.put("datasource.keepalive.time", datasourceKeepaliveTime);
            dbConfigMap.put("datasource.max.lifetime", datasourceMaxLifetime);
            dbConfigMap.put("datasource.minimum.idle", datasourceMinimumIdle);
            dbConfigMap.put("datasource.validation.timeout", datasourceValidationTimeout);
            dbConfigMap.put("datasource.idle.timeout", datasourceIdleTimeout);
            dbConfigMap.put("datasource.leakDetectionThreshold", datasourceLeakDetectionThreshold);
//            dbConfigMap.put("conn.validationQuery", prop.getProperty("conn.validationQuery", "select 1"));
//            dbConfigMap.put("conn.testOnBorrow", prop.getProperty("conn.testOnBorrow", "true"));
//            dbConfigMap.put("conn.maxIdle", prop.getProperty("conn.maxIdle", "16"));
//            dbConfigMap.put("conn.initialSize", prop.getProperty("conn.initialSize", "4"));
            dbConfigMap.put("jms.url", prop.getProperty("jms.url", "tcp://localhost:61616"));
            dbConfigMap.put("jms.user", prop.getProperty("jms.user", "neatlogic"));
            dbConfigMap.put("jms.password", prop.getProperty("jms.password", "123456"));
        } catch (Exception ex) {
            logger.error(ex.getMessage(), ex);
        }
    }

    @Override
    public void setEnvironment(Environment environment) {
        this.environment = (ConfigurableEnvironment) environment;
    }

    @Override
    public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) throws BeansException {
        MutablePropertySources propertySources = environment.getPropertySources();
        propertySources.addLast(new MapPropertySource("localconfig", dbConfigMap));
    }

    @Override
    public int getOrder() {
        return PriorityOrdered.HIGHEST_PRECEDENCE;
    }

}
