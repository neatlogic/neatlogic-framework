package neatlogic.framework.util;

import neatlogic.framework.dto.module.ModuleVo;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.springframework.core.io.Resource;
import org.springframework.core.io.UrlResource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/** 验证模块启动扫描从实际制品中读取版本。 */
public class ChangelogModuleVersionTest {
    private static final long PACKAGED_AT = 1796688000000L;

    @Rule
    public TemporaryFolder tempDir = new TemporaryFolder();

    /** 已裁剪 Maven 元数据的常规发布制品仍能显示版本和修改时间。 */
    @Test
    public void readsVersionFromDeployedJarFilename() throws Exception {
        ModuleVo report = scanModule("report", "neatlogic-report-0.4.0.0-SNAPSHOT.jar", Map.of());
        assertEquals("0.4.0.0-SNAPSHOT", report.getVersion());
        assertEquals(PACKAGED_AT, report.getLastModified().getTime());
        assertNull(report.getChangelogVersion());
    }

    /** ITSM 的模块 ID 与 Maven 制品名不同，优先读取该 JAR 自身的版本。 */
    @Test
    public void prefersOwnMavenVersionOverFilenameAndDependencyMetadata() throws Exception {
        ModuleVo process = scanModule("process", "neatlogic-itsm-4.0.0-20261208.000000-2.jar", Map.of(
                "META-INF/maven/com.neatlogic/neatlogic-itsm-base/pom.properties", "version=1.0.0",
                "META-INF/maven/com.neatlogic/neatlogic-itsm/pom.properties", "version=4.0.0-SNAPSHOT"));
        assertEquals("4.0.0-SNAPSHOT", process.getVersion());
    }

    /** 归档里只有打包依赖的 Maven 元数据时，仍按当前制品名取版本。 */
    @Test
    public void ignoresMavenVersionOfBundledDependency() throws Exception {
        ModuleVo framework = scanModule("framework", "neatlogic-framework-4.0.1.jar", Map.of(
                "META-INF/maven/com.neatlogic/dependency/pom.properties", "version=1.0.0"));
        assertEquals("4.0.1", framework.getVersion());
    }

    /** 构造独立归档，通过模块启动使用的配置扫描入口读取制品信息。 */
    private ModuleVo scanModule(String moduleId, String filename, Map<String, String> metadata) throws Exception {
        Path directory = tempDir.newFolder("module jars").toPath();
        Path jar = directory.resolve(filename);
        String contextPath = "neatlogic/module/" + moduleId + "/" + moduleId + "-servlet-context.xml";
        try (JarOutputStream output = new JarOutputStream(Files.newOutputStream(jar))) {
            for (Map.Entry<String, String> entry : metadata.entrySet()) {
                writeEntry(output, entry.getKey(), entry.getValue());
            }
            writeEntry(output, contextPath, "<beans><module id=\"" + moduleId + "\" groupSort=\"1\"/></beans>");
        }
        Files.setLastModifiedTime(jar, FileTime.fromMillis(PACKAGED_AT));
        Resource context = new UrlResource(URI.create("jar:" + jar.toUri() + "!/" + contextPath));
        PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver() {
            /** 仅提供测试制品中的 Servlet 配置。 */
            @Override
            public Resource[] getResources(String locationPattern) {
                return new Resource[]{context};
            }
        };
        return ChangelogUtil.getModuleListByServletContext(resolver).get(0);
    }

    /** 向测试归档写入一个文本资源。 */
    private void writeEntry(JarOutputStream output, String name, String value) throws Exception {
        output.putNextEntry(new JarEntry(name));
        output.write(value.getBytes(StandardCharsets.UTF_8));
        output.closeEntry();
    }
}
