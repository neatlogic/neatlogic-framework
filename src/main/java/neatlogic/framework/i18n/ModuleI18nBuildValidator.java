package neatlogic.framework.i18n;

import neatlogic.framework.exception.module.ModuleInitRuntimeException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.w3c.dom.Document;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathExpressionException;
import javax.xml.xpath.XPathFactory;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.stream.Stream;

/**
 * 在构建阶段使用运行时加载器校验入口 POM 声明的模块语言资源。
 */
public final class ModuleI18nBuildValidator {
    private static final Logger logger = LoggerFactory.getLogger(ModuleI18nBuildValidator.class);
    private static final Set<String> IGNORED_DIRECTORIES = Set.of(
            ".git", ".idea", "node_modules", "target", "dist", "build", "__pycache__");

    /** 工具类不允许实例化。 */
    private ModuleI18nBuildValidator() {
    }

    /**
     * 读取 Maven 启动时使用的 POM，并输出本次实际校验的资源统计。
     *
     * @param args 唯一参数为入口 POM 文件路径
     */
    public static void main(String[] args) throws Exception {
        try {
            if (args.length != 1 || args[0] == null || args[0].isBlank()) {
                throw new ModuleInitRuntimeException("构建期语言资源校验需要一个入口 POM 文件路径");
            }
            ValidationSummary summary = validatePom(Path.of(args[0]));
            System.out.printf("模块语言资源 Java 校验通过，moduleCount: %d, languageFileCount: %d, keyCount: %d, pom: %s%n",
                    summary.moduleCount(), summary.languageFileCount(), summary.keyCount(), args[0]);
        } catch (Exception ex) {
            logger.error("构建期语言资源校验失败", ex);
            // Maven 日志配置可能隐藏 logger 输出，标准输出中保留完整校验异常链便于定位。
            ex.printStackTrace(System.out);
            throw ex;
        }
    }

    /** 资源收集和缺失检查共用同一份声明清单，所有模块交给同一个加载器查重。 */
    static ValidationSummary validatePom(Path pomPath) throws IOException {
        Path pom = pomPath.toAbsolutePath().normalize();
        Set<Path> moduleDirectories = readModuleDirectories(pom);
        Set<URL> resourceRoots = new LinkedHashSet<>();
        Set<Path> missingModuleDirectories = new LinkedHashSet<>();
        int languageFileCount = 0;
        for (Path moduleDirectory : moduleDirectories) {
            Path resourceRoot = moduleDirectory.resolve("src/main/resources");
            int count = countLanguageFiles(moduleDirectory, resourceRoot);
            if (count > 0) {
                resourceRoots.add(resourceRoot.toUri().toURL());
                languageFileCount += count;
            } else if (containsModuleDescriptor(moduleDirectory)) {
                missingModuleDirectories.add(moduleDirectory);
            }
        }
        if (!missingModuleDirectories.isEmpty()) {
            logger.warn("模块同时缺少中英文语言资源: {}", missingModuleDirectories);
        }
        if (resourceRoots.isEmpty()) {
            throw new ModuleInitRuntimeException("入口 POM 对应的模块未找到语言资源，pom: " + pom);
        }
        try (URLClassLoader classLoader = new URLClassLoader(resourceRoots.toArray(URL[]::new), null)) {
            ModuleI18nCatalog catalog = new ModuleI18nCatalog(classLoader);
            int keyCount = catalog.getOwnerLanguageMessageMap().values().stream()
                    .mapToInt(languageMap -> languageMap.get("zh").size())
                    .sum();
            return new ValidationSummary(catalog.getOwnerLanguageMessageMap().size(), languageFileCount, keyCount);
        }
    }

    /** 仅解析入口 POM 的默认模块和所有 Profile 声明，避免注释和插件配置中的同名元素扩大范围。 */
    private static Set<Path> readModuleDirectories(Path pom) {
        if (!Files.isRegularFile(pom)) {
            throw new ModuleInitRuntimeException("构建期语言资源校验入口 POM 不存在或不是文件，pom: " + pom);
        }
        try {
            // 只需要本地模块声明，禁止解析外部实体或加载外部文档。
            DocumentBuilderFactory factory = DocumentBuilderFactory.newDefaultInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            Document project = factory.newDocumentBuilder().parse(pom.toFile());
            XPath xpath = XPathFactory.newDefaultInstance().newXPath();
            NodeList modules = (NodeList) xpath.evaluate(
                    "/project/modules/module | /project/profiles/profile/modules/module", project, XPathConstants.NODESET);
            if (modules.getLength() == 0) {
                // Framework 独立发布时没有聚合清单，不能把相邻仓库加入校验。
                if ("neatlogic-framework".equals(xpath.evaluate("/project/artifactId", project).trim())) {
                    System.out.println("独立构建，仅校验 Framework 自身语言资源，pom: " + pom);
                    return Set.of(pom.getParent());
                }
                throw new ModuleInitRuntimeException("语言资源校验入口 POM 未声明模块，pom: " + pom);
            }
            Set<Path> directories = new LinkedHashSet<>();
            for (int i = 0; i < modules.getLength(); i++) {
                String module = modules.item(i).getTextContent().trim();
                if (module.isEmpty()) {
                    throw new ModuleInitRuntimeException("入口 POM 的模块路径为空，pom: " + pom);
                }
                // 未激活的 Profile 可以未检出，已检出的模块按相对于入口 POM 的路径去重。
                Path directory = pom.getParent().resolve(module).normalize();
                if (Files.isDirectory(directory)) {
                    directories.add(directory);
                }
            }
            return directories;
        } catch (ParserConfigurationException | SAXException | IOException | XPathExpressionException ex) {
            logger.error("读取语言资源校验入口 POM 失败，pom: {}", pom, ex);
            throw new ModuleInitRuntimeException("读取语言资源校验入口 POM 失败，pom: " + pom, ex);
        }
    }

    /** 仅遍历当前模块的主资源目录，校验语言文件相对路径和 owner，并返回文件数。 */
    private static int countLanguageFiles(Path moduleDirectory, Path resourceRoot) throws IOException {
        if (!Files.isDirectory(resourceRoot)) {
            return 0;
        }
        String expectedOwner = moduleDirectory.getFileName().toString().replaceFirst("^neatlogic-", "");
        int[] count = {0};
        Files.walkFileTree(resourceRoot, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) {
                if (IGNORED_DIRECTORIES.contains(directory.getFileName().toString())) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                String filename = file.getFileName().toString();
                if (!"language_zh.json".equals(filename) && !"language_en.json".equals(filename)) {
                    return FileVisitResult.CONTINUE;
                }
                Path relative = resourceRoot.relativize(file);
                if (relative.getNameCount() != 5 || !relative.startsWith("neatlogic/resources")
                        || !"i18n".equals(relative.getName(3).toString())) {
                    throw new ModuleInitRuntimeException("模块语言资源路径不符合规范，resource: " + file);
                }
                String owner = relative.getName(2).toString();
                if (!owner.equals(expectedOwner)) {
                    throw new ModuleInitRuntimeException("语言资源 owner 与 artifact 目录不一致，resource: " + file
                            + ", expected: " + expectedOwner + ", actual: " + owner);
                }
                count[0]++;
                return FileVisitResult.CONTINUE;
            }
        });
        return count[0];
    }

    /** 判断模块源码中是否声明了模块 servlet 上下文。 */
    private static boolean containsModuleDescriptor(Path moduleDirectory) throws IOException {
        Path sourceDirectory = moduleDirectory.resolve("src/main/java");
        if (!Files.isDirectory(sourceDirectory)) {
            return false;
        }
        try (Stream<Path> files = Files.walk(sourceDirectory)) {
            return files.anyMatch(file -> Files.isRegularFile(file)
                    && file.getFileName().toString().endsWith("-servlet-context.xml"));
        }
    }

    /** 构建校验摘要。 */
    record ValidationSummary(int moduleCount, int languageFileCount, int keyCount) {
    }
}
