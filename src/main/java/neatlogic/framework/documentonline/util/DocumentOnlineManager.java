/*
 * Copyright (C) 2025  TechSure Co., Ltd.  All Rights Reserved.
 * This file is part of the NeatLogic software.
 * Licensed under the NeatLogic Sustainable Use License (NSUL), Version 4.x – 2025.
 * You may use this file only in compliance with the License.
 * See the LICENSE file distributed with this work for the full license text.
 * Unless required by applicable law or agreed to in writing, software distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 */

package neatlogic.framework.documentonline.util;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONException;
import com.alibaba.fastjson.JSONObject;
import neatlogic.framework.common.config.Config;
import neatlogic.framework.common.util.FileUtil;
import neatlogic.framework.documentonline.dto.DocumentOnlineConfigVo;
import neatlogic.framework.documentonline.dto.DocumentOnlineDirectoryVo;
import neatlogic.framework.documentonline.dto.DocumentOnlineVo;
import neatlogic.framework.documentonline.exception.DocumentOnlineDirectoryCreateFailedException;
import neatlogic.framework.documentonline.exception.DocumentOnlineFilePathDuplicateException;
import neatlogic.framework.documentonline.exception.DocumentOnlineIndexBuildFailedException;
import neatlogic.framework.documentonline.exception.DocumentOnlineJarNameIllegalException;
import neatlogic.framework.documentonline.exception.DocumentOnlineJarSyncFailedException;
import neatlogic.framework.documentonline.exception.DocumentOnlineResourceCollectFailedException;
import neatlogic.framework.exception.core.ApiRuntimeException;
import neatlogic.framework.exception.file.FileStorageMediumHandlerNotFoundException;
import neatlogic.framework.exception.file.UploadFileFailedException;
import neatlogic.framework.file.core.FileStorageMediumFactory;
import neatlogic.framework.file.core.IFileStorageHandler;
import neatlogic.framework.util.$;
import neatlogic.framework.util.FileSafeUtil;
import neatlogic.framework.util.HtmlUtil;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.MMapDirectory;
import org.commonmark.node.Node;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.web.multipart.MultipartFile;
import org.wltea.analyzer.lucene.IKAnalyzer;

import java.io.*;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.zip.CRC32;
import java.util.zip.CheckedInputStream;

public class DocumentOnlineManager {

    private final static Logger logger = LoggerFactory.getLogger(DocumentOnlineManager.class);

    private static final String COMMERCIAL_JAR_NAME_PREFIX = "neatlogic-document-online-commercial";

    private static final String COMMUNITY_JAR_NAME_PREFIX = "neatlogic-document-online";

    private static final String SUFFIX = ".jar";

    /**
     * War包外部在线帮助文档Jar包目录
     */
    public static final String OUTSIDE_WAR_DOCUMENTS_ONLINE_JARS = "documentOnlineJars";
    /**
     * 在线帮助文档根目录
     */
    public static final String DIRECTORY_ROOT = "documentonline";
    /**
     * 在线帮助文档索引库位置
     */
    public static final String INDEX_DIRECTORY = System.getProperty("java.io.tmpdir") + File.separator + DIRECTORY_ROOT;

    private static volatile DocumentOnlineDirectoryVo DOCUMENT_ONLINE_DIRECTORY_ROOT = new DocumentOnlineDirectoryVo("root", false);

    public static DocumentOnlineDirectoryVo getDocumentOnlineDirectoryRoot() {
        return DOCUMENT_ONLINE_DIRECTORY_ROOT;
    }

    /** 从文档包读取映射和 Markdown，构建目录及搜索索引。 */
    private static synchronized JSONObject initializeIndex(
            List<String> mappingJsonLocationPatternList,
            List<String> mdFileLocationPatternList,
            boolean outsideWar
    ) {
        JSONObject resultObj = new JSONObject();
        resultObj.put("mappingJsonLocationPatternList", mappingJsonLocationPatternList);
        resultObj.put("mdFileLocationPatternList", mdFileLocationPatternList);
        // 1.采集数据
        Map<String, Resource> mdResourceByPath = new LinkedHashMap<>();
        /**
         * 用于存储documentonline-mapping.json配置文件中的数据，不同模块jar包中都可能存在documentonline-mapping.json配置文件，可能有多个
         */
        List<DocumentOnlineConfigVo> mappingConfigList = new ArrayList<>();
        try {
            ResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
            List<Resource> jsonResourceList = new ArrayList<>();
            if (CollectionUtils.isNotEmpty(mappingJsonLocationPatternList)) {
                for (String locationPattern : mappingJsonLocationPatternList) {
                    Resource[] resources = resolver.getResources(locationPattern);
                    Collections.addAll(jsonResourceList, resources);
                }
            }
            List<String> mappingJsonResourceURLList = new ArrayList<>();
            for (Resource resource : jsonResourceList) {
                String path = resource.getURL().toString();
                mappingJsonResourceURLList.add(path);
                String content = null;
                try (StringWriter writer = new StringWriter(); InputStream inputStream = resource.getInputStream()) {
                    // 读取文件内容
                    IOUtils.copy(inputStream, writer, StandardCharsets.UTF_8);
                    content = writer.toString();
                }
                if (StringUtils.isBlank(content)) {
                    continue;
                }
                try {
                    JSONArray mappingArray = JSON.parseArray(content);
                    for (int i = 0; i < mappingArray.size(); i++) {
                        JSONObject mappingObj = mappingArray.getJSONObject(i);
                        DocumentOnlineConfigVo documentOnlineConfigVo = mappingObj.toJavaObject(DocumentOnlineConfigVo.class);
                        String filePath = documentOnlineConfigVo.getFilePath();
                        if (StringUtils.isBlank(filePath)) {
                            logger.warn($.t("nmfs.documentonlineinitializeindexhandler.executeforalltenant.warn_a", path, i));
                            continue;
                        }
                        String moduleGroup = documentOnlineConfigVo.getModuleGroup();
                        if (StringUtils.isBlank(moduleGroup)) {
                            logger.warn($.t("nmfs.documentonlineinitializeindexhandler.executeforalltenant.warn_b", path, i));
                            continue;
                        }
                        // 旧版导出的映射可能沿用资源 URL 中的路径转义。
                        documentOnlineConfigVo.setFilePath(decodeResourceEntryPath(filePath));
                        if (mappingConfigList.contains(documentOnlineConfigVo)) {
                            continue;
                        }
                        documentOnlineConfigVo.setSource(path);
                        mappingConfigList.add(documentOnlineConfigVo);
                    }
                } catch (JSONException e) {
                    logger.error(e.getMessage(), e);
                }
            }
            resultObj.put("mappingJsonResourceURLList", mappingJsonResourceURLList);
            if (CollectionUtils.isNotEmpty(mdFileLocationPatternList)) {
                for (String locationPattern : mdFileLocationPatternList) {
                    Resource[] resources = resolver.getResources(locationPattern);
                    // 清空旧索引前校验不同文档包中的路径，并保留资源加载顺序。
                    for (Resource resource : resources) {
                        String filePath = getWithinJarAbsoluteFilePathByURL(resource.getURL());
                        System.out.println("filePath = " + filePath);
                        if (mdResourceByPath.putIfAbsent(filePath, resource) != null) {
                            throw new DocumentOnlineFilePathDuplicateException(filePath);
                        }
                    }
                }
            }
        } catch (DocumentOnlineFilePathDuplicateException e) {
            throw e;
        } catch (Exception e) {
            // 资源采集失败时终止本次加载，避免用部分文档覆盖原有目录和索引。
            throw new DocumentOnlineResourceCollectFailedException(e);
        }
        if (!mdResourceByPath.isEmpty()) {
            DocumentOnlineDirectoryVo documentOnlineDirectoryVo = new DocumentOnlineDirectoryVo("root", false);
            // 1.创建分词器
            Analyzer analyzer = new IKAnalyzer(true);
            // 2.创建dir目录对象，目录对象表示索引库的位置
            // 3.创建IndexWriterConfig对象，这个对象中指定切分词使用的分词器
            IndexWriterConfig config = new IndexWriterConfig(analyzer);
            // 构建中断时由写入器关闭操作回滚未提交的删除和写入，保留原索引。
            config.setCommitOnClose(false);
            boolean committed = false;
            // 4.创建IndexWriter输出流对象，指定输出的位置和使用的config初始化对象
            try (Directory dir = MMapDirectory.open(Paths.get(INDEX_DIRECTORY));
                 IndexWriter indexWriter = new IndexWriter(dir, config)) {
                // 5.删除之前索引数据，然后在重新生成
                indexWriter.deleteAll();
                System.out.println($.t("nmfs.documentonlineinitializeindexhandler.executeforalltenant.system_out_println", INDEX_DIRECTORY));
                List<String> mdResourceURLList = new ArrayList<>();
                for (Map.Entry<String, Resource> entry : mdResourceByPath.entrySet()) {
                    String filePath = entry.getKey();
                    Resource resource = entry.getValue();
                    String filename = resource.getFilename().substring(0, resource.getFilename().length() - 3);
                    int index = filename.indexOf(".");
                    if (index != -1) {
                        String sort = filename.substring(0, index);
                        if (StringUtils.isNumeric(sort)) {
                            filename = filename.substring(index + 1);
                        }
                    }
                    String path = resource.getURL().toString();
                    mdResourceURLList.add(path);
                    List<DocumentOnlineConfigVo> configList = new ArrayList<>();
                    // 根据文件路径找到配置映射信息，分析出文件所属的模块组、菜单，定位的锚点
                    List<DocumentOnlineConfigVo> mappingConfigs = getMappingConfigByFilePath(filePath, mappingConfigList);
                    if (CollectionUtils.isNotEmpty(mappingConfigs)) {
                        for (DocumentOnlineConfigVo documentOnlineConfigVo : mappingConfigs) {
                            if (StringUtils.isNotBlank(documentOnlineConfigVo.getModuleGroup())) {
                                DocumentOnlineConfigVo configVo = new DocumentOnlineConfigVo(documentOnlineConfigVo);
                                // 主文档必须绑定到具体的 Markdown 文件和路由，目录和通配符映射继续用于列表。
                                String menu = configVo.getMenu();
                                if (!filePath.equals(configVo.getFilePath()) || StringUtils.isBlank(menu)
                                        || StringUtils.containsAny(menu, '*', '?')) {
                                    configVo.setPrimary(null);
                                }
                                configVo.setFilePath(filePath);
                                configList.add(configVo);
                            }
                        }
                    }
                    List<String> upwardNameList = new ArrayList<>();
                    // 内置文档通过类路径读取，外置文档保留受白名单校验的 Jar 位置。
                    String resourcePath = getResourceEntryPath(path);
                    if (outsideWar) {
                        resourcePath = path;
                    }
                    DocumentOnlineDirectoryVo directory = buildDirectory(documentOnlineDirectoryVo, filePath, resourcePath, configList);
                    if (directory != null) {
                        upwardNameList = directory.getUpwardNameList();
                    }
                    String content = "";
                    try (StringWriter writer = new StringWriter(); InputStream inputStream = resource.getInputStream()) {
                        // 读取文件内容
                        IOUtils.copy(inputStream, writer, StandardCharsets.UTF_8);
                        content = writer.toString();
                    }
                    Document document = new Document();
                    // 创建域对象并且放入到文档中
                    // 文件路径字段不分词
                    document.add(new StringField("filePath", filePath, Field.Store.YES));
                    // 上层名称列表字段不分词
                    document.add(new StringField("upwardNameList", JSON.toJSONString(upwardNameList), Field.Store.YES));
                    // 文件名称字段分词
                    document.add(new TextField("fileName", filename, Field.Store.YES));
                    // 文件内容字段分词
                    document.add(new TextField("content", content, Field.Store.YES));
                    indexWriter.addDocument(document);
                }
                resultObj.put("mdResourceURLList", mdResourceURLList);
                // 先完成目录排序并禁止添加子节点，索引提交成功后再发布对应目录。
                documentOnlineDirectoryVo.noAllowedAddChild();
                indexWriter.commit();
                DOCUMENT_ONLINE_DIRECTORY_ROOT = documentOnlineDirectoryVo;
                committed = true;
            } catch (Exception e) {
                // 提交前失败时保留原目录并向上抛出异常，提交后的资源关闭异常仅记录日志。
                if (!committed) {
                    throw new DocumentOnlineIndexBuildFailedException(e);
                }
                logger.error(e.getMessage(), e);
            }
            resultObj.put("DOCUMENT_ONLINE_DIRECTORY_ROOT", documentOnlineDirectoryVo);
        }
        for (DocumentOnlineConfigVo documentOnlineConfigVo : mappingConfigList) {
            if (!documentOnlineConfigVo.isUsed()) {
                logger.warn($.t("nmfs.documentonlineinitializeindexhandler.executeforalltenant.warn_c") + JSON.toJSONString(documentOnlineConfigVo));
            }
        }
        resultObj.put("mappingConfigList", mappingConfigList);
        return resultObj;
    }

    /**
     * 根据文件路径找到documentonline-mapping.json配置文件设置的映射信息
     *
     * @param filePath 文件路径
     * @return 映射信息
     */
    private static List<DocumentOnlineConfigVo> getMappingConfigByFilePath(String filePath, List<DocumentOnlineConfigVo> mappingConfigList) {
        List<DocumentOnlineConfigVo> resultList = new ArrayList<>();
        for (DocumentOnlineConfigVo documentOnlineConfigVo : mappingConfigList) {
            if (filePath.startsWith(documentOnlineConfigVo.getFilePath())) {
                if (!resultList.contains(documentOnlineConfigVo)) {
                    resultList.add(documentOnlineConfigVo);
                    documentOnlineConfigVo.setUsed(true);
                }
            }
        }
        return resultList;
    }

    /**
     * 构建在线帮助文档目录
     *
     * @param root
     * @param filePath
     */
    private static DocumentOnlineDirectoryVo buildDirectory(DocumentOnlineDirectoryVo root, String filePath, String path, List<DocumentOnlineConfigVo> configList) {
        int directoryRootIndex = filePath.indexOf(DIRECTORY_ROOT);
        String substr = filePath.substring(directoryRootIndex + DIRECTORY_ROOT.length() + 1);
        List<String> nameList = new ArrayList<>();
        DocumentOnlineDirectoryVo parent = root;
        String[] split = substr.split("/");
        for (String name : split) {
            boolean isFile = false;
            if (name.endsWith(".md")) {
                isFile = true;
                name = name.substring(0, name.length() - 3);
            }
            Integer prefix = null;
            int index = name.indexOf(".");
            if (index != -1) {
                String sort = name.substring(0, index);
                if (StringUtils.isNumeric(sort)) {
                    prefix = Integer.valueOf(sort);
                    name = name.substring(index + 1);
                }
            }
            nameList.add(name);
            if (isFile) {
                List<String> upwardNameList = new LinkedList<>(nameList);
                upwardNameList.remove(0);
                DocumentOnlineDirectoryVo child = new DocumentOnlineDirectoryVo(prefix, name, true, upwardNameList, path, configList);
                parent.addChild(child);
                return child;
            }
            DocumentOnlineDirectoryVo child = null;
            List<DocumentOnlineDirectoryVo> children = parent.getChildren();
            for (DocumentOnlineDirectoryVo childVo : children) {
                if (Objects.equals(childVo.getName(), name)) {
                    child = childVo;
                }
            }
            if (child == null) {
                List<String> upwardNameList = new LinkedList<>(nameList);
                upwardNameList.remove(0);
                child = new DocumentOnlineDirectoryVo(prefix, name, false, upwardNameList);
                parent.addChild(child);
            }
            parent = child;
        }
        return null;
    }


    public static String interceptsSpecifiedNumberOfCharacters(InputStream inputStream, int skip, int number) throws IOException {
        Parser parser = Parser.builder().build();
        HtmlRenderer renderer = HtmlRenderer.builder().build();
        StringBuilder stringBuilder = new StringBuilder();
        try (InputStreamReader inputStreamReader = new InputStreamReader(inputStream);
             BufferedReader bufferedReader = new BufferedReader(inputStreamReader)) {
            bufferedReader.skip(skip);
            while (stringBuilder.length() < number) {
                String lineContent = bufferedReader.readLine();
                if (lineContent == null) {
                    break;
                }
                if (StringUtils.isBlank(lineContent)) {
                    continue;
                }
                // 1.先把这行内容中HTML标签去掉，因为第2步中将markdown语法转换成HTML标签时，会把原有的HTML标签中的尖括号转成实体字符
                // 例如：<img src="https://img.shields.io/badge/License-Apache%202.0-blue.svg" /></a>
                // 转换成 <pre><code>    &lt;img src=&quot;https://img.shields.io/badge/License-Apache%202.0-blue.svg&quot; /&gt;&lt;/a&gt;</code></pre>
                lineContent = HtmlUtil.removeHtml(lineContent);
                if (StringUtils.isBlank(lineContent)) {
                    continue;
                }
                // 2.把这行内容中markdown语法转换成HTML标签
                Node document = parser.parse(lineContent);
                String html = renderer.render(document);
                // 3.再次把这行内容中HTML标签去掉
                lineContent = HtmlUtil.removeHtml(html);
                if (StringUtils.isBlank(lineContent)) {
                    continue;
                }
                stringBuilder.append(" ");
                if (lineContent.length() > number - stringBuilder.length()) {
                    stringBuilder.append(lineContent.substring(0, number - stringBuilder.length()));
                } else {
                    stringBuilder.append(lineContent);
                }
            }
        }
        return stringBuilder.toString();
    }


    public static List<DocumentOnlineVo> getAllFileList(DocumentOnlineDirectoryVo directory, String moduleGroup, String menu) {
        return getAllFileListAndSort(directory, moduleGroup, menu);
    }

    /**
     * 通过递归，获取某个目录下的指定模块、指定菜单下的文件，并且排序
     * @param directory 目录
     * @param moduleGroup 指定模块
     * @param menu 指定菜单
     * @return 返回文件列表
     */
    private static List<DocumentOnlineVo> getAllFileListAndSort(DocumentOnlineDirectoryVo directory, String moduleGroup, String menu) {
        List<DocumentOnlineVo> list = getAllFileListUseRecurve(directory, moduleGroup, menu);
        list.sort((o1, o2) -> {
            if (o1.getPrefix() != null && o2.getPrefix() != null) {
                return Integer.compare(o1.getPrefix(), o2.getPrefix());
            } else if (o1.getPrefix() != null && o2.getPrefix() == null) {
                return -1;
            } else if (o1.getPrefix() == null && o2.getPrefix() != null) {
                return 1;
            } else {
                return String.CASE_INSENSITIVE_ORDER.compare(o1.getFileName(), o2.getFileName());
            }
        });
        return list;
    }

    /**
     * 通过递归，获取某个目录下的指定模块、指定菜单下的文件
     * @param directory 目录
     * @param moduleGroup 指定模块
     * @param menu 指定菜单
     * @return 返回文件列表
     */
    private static List<DocumentOnlineVo> getAllFileListUseRecurve(DocumentOnlineDirectoryVo directory, String moduleGroup, String menu) {
        List<DocumentOnlineVo> list = new ArrayList<>();
        for (DocumentOnlineDirectoryVo child : directory.getChildren()) {
            if (child.getIsFile()) {
                JSONObject returnObj = new JSONObject();
                if (StringUtils.isBlank(moduleGroup) || child.belongToOwner(moduleGroup, menu, returnObj)) {
                    DocumentOnlineVo documentOnlineVo = new DocumentOnlineVo();
                    documentOnlineVo.setUpwardNameList(child.getUpwardNameList());
                    documentOnlineVo.setPrefix(child.getPrefix());
                    documentOnlineVo.setFileName(child.getName());
                    documentOnlineVo.setFilePath(child.getFilePath());
                    String anchorPoint = returnObj.getString("anchorPoint");
                    documentOnlineVo.setAnchorPoint(anchorPoint);
                    documentOnlineVo.setConfigList(child.getConfigList());
                    list.add(documentOnlineVo);
                }
            } else {
                list.addAll(getAllFileListUseRecurve(child, moduleGroup, menu));
            }
        }
        return list;
    }

    public static List<DocumentOnlineVo> getAllFileList(DocumentOnlineDirectoryVo directory) {
        return getAllFileListAndSort(directory, null, null);
    }

    public static DocumentOnlineDirectoryVo getDocumentOnlineDirectoryByFilePath(String filePath) {
        if (StringUtils.isBlank(filePath)) {
            return null;
        }
        int directoryRootIndex = filePath.indexOf(DocumentOnlineManager.DIRECTORY_ROOT);
        filePath = filePath.substring(directoryRootIndex);
        DocumentOnlineDirectoryVo directory = DocumentOnlineManager.getDocumentOnlineDirectoryRoot();
        String[] directoryNameList = filePath.split("/");
        for (int i = 1; i < directoryNameList.length; i++) {
            String directoryName = directoryNameList[i];
            // 标记是否找到对应的目录
            boolean flag = false;
            for (DocumentOnlineDirectoryVo child : directory.getChildren()) {
                String childName = child.getName();
                if (child.getIsFile()) {
                    childName += ".md";
                }
                if (child.getPrefix() != null) {
                    childName = child.getPrefix() + "." + childName;
                }
                if (Objects.equals(childName, directoryName)) {
                    directory = child;
                    flag = true;
                    break;
                }
            }
            if (!flag) {
                return null;
            }
        }
        return directory;
    }

    public static String getResourceLocationPatternByFilePath(String filePath) {
        // 在线文档资源下载的安全边界统一交给FileSafeUtil，避免classpath/jar路径校验散落在业务类中。
        return FileSafeUtil.getSafeClasspathResourceLocationPattern(
                filePath,
                Config.DATA_HOME() + OUTSIDE_WAR_DOCUMENTS_ONLINE_JARS,
                Arrays.asList(COMMERCIAL_JAR_NAME_PREFIX, COMMUNITY_JAR_NAME_PREFIX),
                SUFFIX,
                "neatlogic/"
        );
    }

    /** 还原资源 URL 路径中的转义，以文档包内的原始文件名匹配配置。 */
    public static String getWithinJarAbsoluteFilePathByURL(URL url) {
        return decodeResourceEntryPath(getResourceEntryPath(url.toString()));
    }

    /** 还原路径转义，保留原始文件名中的加号和未转义的百分号。 */
    private static String decodeResourceEntryPath(String entryPath) {
        try {
            return URLDecoder.decode(entryPath.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ex) {
            return entryPath;
        }
    }

    /** 提取可交给类路径加载器的资源位置，保留空格等字符的 URL 转义。 */
    private static String getResourceEntryPath(String path) {
        int separatorIndex = path.lastIndexOf("/neatlogic/resources/");
        return path.substring(separatorIndex + 1);
    }

    /** 启动和 AI 按需加载时默认允许回退到内置文档。 */
    public static JSONObject LoadDocumentsOutsideWar() {
        return LoadDocumentsOutsideWar(true);
    }

    /**
     * 从war包外部加载在线文档。
     * @param fallbackToWithinWar 外置文档不可用且没有可用目录时是否回退到内置文档
     * @return 本次加载结果，保留原目录时返回当前可用目录
     */
    public static synchronized JSONObject LoadDocumentsOutsideWar(boolean fallbackToWithinWar) {
        // 手动导入或加载只读取外置文档，异常直接交给调用方处理。
        if (!fallbackToWithinWar) {
            return loadExternalDocuments();
        }
        try {
            // 没有扫描到文档时也会返回扫描路径，只有生成目录才表示本次加载成功。
            JSONObject resultObj = loadExternalDocuments();
            if (resultObj.containsKey("DOCUMENT_ONLINE_DIRECTORY_ROOT")) {
                return resultObj;
            }
        } catch (Exception e) {
            logger.error("外置在线文档加载失败", e);
        }
        // 保留已发布的目录和索引，仅在没有可用目录时加载内置文档，内置加载异常继续抛出。
        if (CollectionUtils.isEmpty(DOCUMENT_ONLINE_DIRECTORY_ROOT.getChildren())) {
            return LoadDocumentsWithinWar();
        }
        // 返回已有目录，避免调用方将空结果误判为需要重新加载内置文档。
        JSONObject resultObj = new JSONObject();
        resultObj.put("DOCUMENT_ONLINE_DIRECTORY_ROOT", DOCUMENT_ONLINE_DIRECTORY_ROOT);
        return resultObj;
    }

    /** 仅加载外置文档，由调用方决定是否回退。 */
    private static JSONObject loadExternalDocuments() {
        String documentOnlineHomeDirPath = Config.DATA_HOME() + OUTSIDE_WAR_DOCUMENTS_ONLINE_JARS;
        File documentOnlineHome = new File(documentOnlineHomeDirPath);
        if (!documentOnlineHome.exists()) {
            if (!documentOnlineHome.mkdirs()) {
                // 创建失败时保留目标目录路径，便于排查权限或路径问题。
                throw new DocumentOnlineDirectoryCreateFailedException(documentOnlineHomeDirPath);
            }
        }
        {
            File[] listFiles = documentOnlineHome.listFiles();
            if (listFiles != null) {
                List<String> filePathList = new ArrayList<>();
                filePathList.add(new File(documentOnlineHomeDirPath + "/" + COMMERCIAL_JAR_NAME_PREFIX + SUFFIX).getPath());
                filePathList.add(new File(documentOnlineHomeDirPath + "/" + COMMUNITY_JAR_NAME_PREFIX + SUFFIX).getPath());
                for (File file : listFiles) {
                    if (!filePathList.contains(file.getPath())) {
                        boolean delete = file.delete();
                    }
                }
            }
        }
        // 只扫描本次确认存在且校验通过的文档包，避免重新加载远端已删除的缓存。
        List<String> mappingJsonLocationPatternList = new ArrayList<>();
        List<String> mdFileLocationPatternList = new ArrayList<>();
        try {
            List<String> filePathList = new ArrayList<>();
            filePathList.add(documentOnlineHomeDirPath + "/" + COMMERCIAL_JAR_NAME_PREFIX + SUFFIX);
            filePathList.add(documentOnlineHomeDirPath + "/" + COMMUNITY_JAR_NAME_PREFIX + SUFFIX);
            // 同一次加载使用同一存储配置判断文件是否存在及是否需要同步。
            String handlerName = Config.FILE_HANDLER();
            for (String filePath : filePathList) {
                String storagePath = handlerName + ":" + filePath;
                if (!FileUtil.exists(storagePath)) {
                    // 原目录可能仍引用缓存文件，远端不存在时仅排除本次加载。
                    continue;
                }
                Path targetPath = Paths.get(filePath);
                if ("FILE".equalsIgnoreCase(handlerName)) {
                    // 本地存储直接校验原文件，无需下载或替换。
                    validateDocumentJar(targetPath);
                } else {
                    syncDocumentJar(storagePath, targetPath);
                }
                mappingJsonLocationPatternList.add("jar:file:" + filePath + "!/neatlogic/**/documentonline-mapping.json");
                mdFileLocationPatternList.add("jar:file:" + filePath + "!/neatlogic/**/*.md");
            }
        } catch (ApiRuntimeException e) {
            // 保留原有文档包校验异常。
            throw e;
        } catch (Exception e) {
            // 同步失败时终止外置加载，由调用方决定是否回退到内置文档。
            throw new DocumentOnlineJarSyncFailedException(e);
        }
        // 没有有效文档包时沿用原有的空结果处理。
        if (!mdFileLocationPatternList.isEmpty()) {
            return DocumentOnlineManager.initializeIndex(mappingJsonLocationPatternList, mdFileLocationPatternList, true);
        }
        return new JSONObject();
    }

    /** 在扫描目录外暂存远端文档包，下载和校验成功后才允许替换缓存。 */
    private static void syncDocumentJar(String storagePath, Path targetPath) throws Exception {
        Path tempFile = Files.createTempFile(Paths.get(Config.DATA_HOME()), "documentonline-", ".tmp");
        try {
            try (InputStream inputStream = FileUtil.getData(storagePath)) {
                Files.copy(inputStream, tempFile, StandardCopyOption.REPLACE_EXISTING);
            }
            validateDocumentJar(tempFile);
            // 同大小的 JAR 也可能包含不同正文，逐字节比较后再原子替换。
            if (!Files.exists(targetPath) || Files.mismatch(tempFile, targetPath) != -1L) {
                Files.move(tempFile, targetPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            // 清理失败不掩盖原始下载或校验异常。
            try {
                Files.deleteIfExists(tempFile);
            } catch (IOException e) {
                logger.warn(e.getMessage(), e);
            }
        }
    }

    /**
     * 从war包内部加载在线文档
     * @return
     */
    public static JSONObject LoadDocumentsWithinWar() {
        String classpathRoot = "neatlogic/resources/**/" + DIRECTORY_ROOT + "/";
        String mappingJsonLocationPattern = "classpath*:" + classpathRoot + "**/documentonline-mapping.json";
        String mdFileLocationPattern = "classpath*:" + classpathRoot + "**/*.md";
        return DocumentOnlineManager.initializeIndex(List.of(mappingJsonLocationPattern), List.of(mdFileLocationPattern), false);
    }

    /** 先确定单个文档包的正式路径，上传及校验完成前保留原包。 */
    public static JSONObject importJar(MultipartFile multipartFile) throws Exception {
        String documentOnlineHomeDirPath = Config.DATA_HOME() + OUTSIDE_WAR_DOCUMENTS_ONLINE_JARS;
        // neatlogic-document-online-0.4.0.0-SNAPSHOT.jar neatlogic-document-online-commercial-0.4.0.0-SNAPSHOT.jar
        String oldFileName = multipartFile.getOriginalFilename();
        String filePath;
        if (StringUtils.isNotBlank(oldFileName) && oldFileName.endsWith(SUFFIX)) {
            // 商业版名称包含社区版前缀，沿用原来的判断顺序。
            if (oldFileName.startsWith(COMMERCIAL_JAR_NAME_PREFIX)) {
                filePath = documentOnlineHomeDirPath + "/" + COMMERCIAL_JAR_NAME_PREFIX + SUFFIX;
            } else if (oldFileName.startsWith(COMMUNITY_JAR_NAME_PREFIX)) {
                filePath = documentOnlineHomeDirPath + "/" + COMMUNITY_JAR_NAME_PREFIX + SUFFIX;
            } else {
                throw new DocumentOnlineJarNameIllegalException(oldFileName);
            }
        } else {
            throw new DocumentOnlineJarNameIllegalException(oldFileName);
        }

        // 只记录旧包是否存在，不提前删除，保留原有返回字段。
        JSONObject jsonObj = new JSONObject();
        String handlerName = Config.FILE_HANDLER();
        IFileStorageHandler handler = FileStorageMediumFactory.getHandler(handlerName);
        if (handler == null) {
            throw new FileStorageMediumHandlerNotFoundException(handlerName);
        }
        if (handler.isExit(handlerName + ":" + filePath)) {
            jsonObj.put("exists", true);
        }

        // 暂存在数据根目录，避免外置文档加载任务清理或扫描尚未写完的文件。
        Path tempFile = Files.createTempFile(Files.createDirectories(Paths.get(Config.DATA_HOME())), "documentonline-", ".tmp");
        try {
            long size;
            try (InputStream inputStream = multipartFile.getInputStream();
                 OutputStream outputStream = Files.newOutputStream(tempFile)) {
                size = IOUtils.copyLarge(inputStream, outputStream);
            }
            // 拒绝空文件、上传中断或内容损坏的文档包。
            if (size == 0 || size != multipartFile.getSize()) {
                throw new UploadFileFailedException("在线文档JAR包为空或上传不完整");
            }
            validateDocumentJar(tempFile);
            if ("FILE".equalsIgnoreCase(handlerName)) {
                // 本地只允许原子替换，移动失败时不直接覆盖原文件。
                Path target = Paths.get(filePath);
                Files.createDirectories(target.getParent());
                Files.move(tempFile, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                jsonObj.put("path", "file:" + filePath);
            } else {
                // 直接调用配置的存储处理器，防止远端失败后用已消耗的流覆盖本地缓存。
                try (InputStream inputStream = Files.newInputStream(tempFile)) {
                    // RustFS 固定路径上传使用 available() 作为请求长度，避免大文件被截断。
                    if ("RUSTFS".equalsIgnoreCase(handlerName) && inputStream.available() != size) {
                        throw new UploadFileFailedException("在线文档JAR包上传长度不匹配");
                    }
                    String path = handler.saveData(inputStream, "application/zip", filePath);
                    if (StringUtils.isBlank(path)) {
                        throw new UploadFileFailedException("在线文档JAR包保存失败，存储路径为空");
                    }
                    jsonObj.put("path", path);
                }
            }
            return jsonObj;
        } finally {
            // 清理失败只记录日志，避免掩盖上传异常或将已完成的替换误报为失败。
            try {
                Files.deleteIfExists(tempFile);
            } catch (IOException e) {
                logger.warn(e.getMessage(), e);
            }
        }
    }

    /** 逐项读取并校验长度和 CRC，避免仅能打开目录但正文已损坏的 JAR 覆盖旧包。 */
    private static void validateDocumentJar(Path tempFile) throws IOException {
        try (JarFile jar = new JarFile(tempFile.toFile())) {
            Enumeration<JarEntry> entries = jar.entries();
            byte[] buffer = new byte[8192];
            CRC32 crc = new CRC32();
            boolean hasFile = false;
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                if (entry.isDirectory()) {
                    continue;
                }
                hasFile = true;
                crc.reset();
                // 复用缓冲区校验文件内容，无需解压到磁盘。
                try (CheckedInputStream inputStream = new CheckedInputStream(jar.getInputStream(entry), crc)) {
                    long size = IOUtils.copyLarge(inputStream, OutputStream.nullOutputStream(), buffer);
                    if (size != entry.getSize() || crc.getValue() != entry.getCrc()) {
                        throw new UploadFileFailedException("在线文档JAR包内容损坏");
                    }
                }
            }
            if (!hasFile) {
                throw new UploadFileFailedException("在线文档JAR包中没有文件");
            }
        }
    }
}
