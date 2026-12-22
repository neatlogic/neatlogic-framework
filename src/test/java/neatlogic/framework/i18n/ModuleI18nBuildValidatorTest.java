package neatlogic.framework.i18n;

import neatlogic.framework.exception.module.ModuleInitRuntimeException;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertThrows;

/** 验证构建入口对入口 POM 和模块覆盖范围的约束。 */
public class ModuleI18nBuildValidatorTest {
    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    /** 规范双语资源应返回完整构建摘要。 */
    @Test
    public void validatesPomAndReturnsSummary() throws Exception {
        Path workspace = temporaryFolder.newFolder("valid-workspace").toPath();
        Path pom = writeWebrootPom(workspace, "neatlogic-sample");
        writeBundle(workspace, "neatlogic-sample", "sample", "zh", "{\"sample\":{\"name\":\"示例\"}}");
        writeBundle(workspace, "neatlogic-sample", "sample", "en", "{\"sample\":{\"name\":\"Sample\"}}");

        ModuleI18nBuildValidator.ValidationSummary summary = ModuleI18nBuildValidator.validatePom(pom);

        assertEquals(1, summary.moduleCount());
        assertEquals(2, summary.languageFileCount());
        assertEquals(1, summary.keyCount());
    }

    /** 资源 owner 必须与 artifact 目录名称一致。 */
    @Test
    public void rejectsOwnerThatDoesNotMatchModuleDirectory() throws Exception {
        Path workspace = temporaryFolder.newFolder("owner-mismatch").toPath();
        Path pom = writeWebrootPom(workspace, "neatlogic-sample");
        writeBundle(workspace, "neatlogic-sample", "wrong", "zh", "{\"sample\":\"示例\"}");
        writeBundle(workspace, "neatlogic-sample", "wrong", "en", "{\"sample\":\"Sample\"}");

        assertValidationFails(pom, "owner 与 artifact 目录不一致");
    }

    /** 已声明的模块同时缺少中英文资源时仅警告，不阻断其他模块校验。 */
    @Test
    public void warnsAndContinuesForModuleWithoutLanguageResources() throws Exception {
        Path workspace = temporaryFolder.newFolder("missing-bundle").toPath();
        Path pom = writeWebrootPom(workspace, "neatlogic-sample", "neatlogic-missing");
        writeBundle(workspace, "neatlogic-sample", "sample", "zh", "{\"sample\":\"示例\"}");
        writeBundle(workspace, "neatlogic-sample", "sample", "en", "{\"sample\":\"Sample\"}");
        Path descriptor = workspace.resolve(
                "neatlogic-missing/src/main/java/neatlogic/module/missing/missing-servlet-context.xml");
        Files.createDirectories(descriptor.getParent());
        Files.writeString(descriptor, "<beans/>", StandardCharsets.UTF_8);

        ModuleI18nBuildValidator.ValidationSummary summary = ModuleI18nBuildValidator.validatePom(pom);

        assertEquals(1, summary.moduleCount());
        assertEquals(2, summary.languageFileCount());
        assertEquals(1, summary.keyCount());
    }

    /** 单语言资源必须由运行时加载器拒绝。 */
    @Test
    public void rejectsMissingLanguageMirror() throws Exception {
        Path workspace = temporaryFolder.newFolder("missing-language").toPath();
        Path pom = writeWebrootPom(workspace, "neatlogic-sample");
        writeBundle(workspace, "neatlogic-sample", "sample", "zh", "{\"sample\":\"示例\"}");

        assertValidationFails(pom, "未找到模块语言资源，language: en");
    }

    /** 中英文 key 不一致时必须由运行时校验规则拒绝。 */
    @Test
    public void rejectsDifferentLanguageKeys() throws Exception {
        Path workspace = temporaryFolder.newFolder("key-mismatch").toPath();
        Path pom = writeWebrootPom(workspace, "neatlogic-sample");
        writeBundle(workspace, "neatlogic-sample", "sample", "zh", "{\"sample\":\"示例\"}");
        writeBundle(workspace, "neatlogic-sample", "sample", "en", "{\"other\":\"Sample\"}");

        assertValidationFails(pom, "模块中英文 key 不一致");
    }

    /** 构建入口必须向标准输出打印包含资源上下文的完整异常链。 */
    @Test
    public void printsDuplicateFieldFailureToStandardOutputAndRethrows() throws Exception {
        Path workspace = temporaryFolder.newFolder("duplicate-field").toPath();
        Path pom = writeWebrootPom(workspace, "neatlogic-sample");
        writeBundle(workspace, "neatlogic-sample", "sample", "zh",
                "{\"nfae\":\"示例一\",\"nfae\":\"示例二\"}");
        writeBundle(workspace, "neatlogic-sample", "sample", "en", "{\"nfae\":\"Sample\"}");
        PrintStream originalOutput = System.out;
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(output, true, StandardCharsets.UTF_8));
            ModuleInitRuntimeException ex = assertThrows(ModuleInitRuntimeException.class,
                    () -> ModuleI18nBuildValidator.main(new String[]{pom.toString()}));
            assertTrue(ex.getMessage(), ex.getMessage().contains("读取模块语言资源失败"));
        } finally {
            System.setOut(originalOutput);
        }

        String consoleOutput = output.toString(StandardCharsets.UTF_8);
        assertTrue(consoleOutput, consoleOutput.contains("读取模块语言资源失败"));
        assertTrue(consoleOutput, consoleOutput.contains("Duplicate field 'nfae'"));
        assertTrue(consoleOutput, consoleOutput.contains("owner: sample"));
        assertTrue(consoleOutput, consoleOutput.contains("language: zh"));
        assertTrue(consoleOutput, consoleOutput.contains("language_zh.json"));
    }

    /** 只读指定的聚合清单，跳过嵌套副本、注释和插件配置，未激活的 Profile 也参与查重。 */
    @Test
    public void usesOnlyRequestedPomAndAllItsProfiles() throws Exception {
        Path workspace = temporaryFolder.newFolder("two-entries").toPath();
        Path webroot = writeWebrootPom(workspace, "neatlogic-sample", "neatlogic-extra");
        Path springBoot = workspace.resolve("neatlogic-springboot/pom.xml");
        Files.createDirectories(springBoot.getParent());
        Files.writeString(springBoot, """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                    <modules>
                        <module>../neatlogic-sample</module>
                        <!-- <module>../neatlogic-extra</module> -->
                    </modules>
                    <profiles>
                        <profile>
                            <id>commercial</id>
                            <modules>
                                <module>.././neatlogic-sample</module>
                                <module>../neatlogic-commercial</module>
                                <module>../neatlogic-not-checked-out</module>
                            </modules>
                        </profile>
                    </profiles>
                    <build><plugins><plugin><configuration>
                        <modules><module>../neatlogic-extra</module></modules>
                    </configuration></plugin></plugins></build>
                </project>
                """);
        writePair(workspace, "neatlogic-sample", "sample", "common");
        writePair(workspace, "neatlogic-itom-all/neatlogic-sample", "sample", "common");
        writePair(workspace, "neatlogic-extra", "extra", "common");
        writePair(workspace, "neatlogic-commercial", "commercial", "commercial");

        ModuleI18nBuildValidator.ValidationSummary summary = ModuleI18nBuildValidator.validatePom(springBoot);
        assertEquals(2, summary.moduleCount());
        assertEquals(4, summary.languageFileCount());
        assertEquals(2, summary.keyCount());
        assertValidationFails(webroot, "模块语言资源存在重复 key");
        writePair(workspace, "neatlogic-commercial", "commercial", "common");
        assertValidationFails(springBoot, "模块语言资源存在重复 key");
    }

    /** 独立构建时即使相邻仓库有聚合 POM，也只使用框架自身的语言文件。 */
    @Test
    public void validatesOnlyFrameworkForStandaloneBuild() throws Exception {
        Path workspace = temporaryFolder.newFolder("standalone").toPath();
        writeWebrootPom(workspace, "neatlogic-framework", "neatlogic-extra");
        Path pom = workspace.resolve("neatlogic-framework/pom.xml");
        Files.writeString(pom, "<project><artifactId>neatlogic-framework</artifactId></project>");
        writePair(workspace, "neatlogic-framework", "framework", "common");
        writePair(workspace, "neatlogic-extra", "extra", "common");

        assertEquals(1, ModuleI18nBuildValidator.validatePom(pom).moduleCount());
    }

    /** 入口丢失、损坏或无声明时停止校验，不能用工作区中其他 POM 代替。 */
    @Test
    public void rejectsMissingOrInvalidPomWithoutFallback() throws Exception {
        Path workspace = temporaryFolder.newFolder("invalid-pom").toPath();
        writeWebrootPom(workspace, "neatlogic-sample");
        writePair(workspace, "neatlogic-sample", "sample", "sample");
        Path pom = workspace.resolve("neatlogic-springboot/pom.xml");
        Files.createDirectories(pom.getParent());
        assertValidationFails(pom, "入口 POM 不存在或不是文件");
        Files.writeString(pom, "<project>");
        assertValidationFails(pom, "读取语言资源校验入口 POM 失败");
        Files.writeString(pom, "<project/>");
        assertValidationFails(pom, "入口 POM 未声明模块");
    }

    /** 已声明模块内放错目录的语言文件仍应导致构建失败。 */
    @Test
    public void rejectsMisplacedLanguageFileInsideDeclaredModule() throws Exception {
        Path workspace = temporaryFolder.newFolder("bad-path").toPath();
        Path pom = writeWebrootPom(workspace, "neatlogic-sample");
        writePair(workspace, "neatlogic-sample", "sample", "sample");
        Files.writeString(workspace.resolve("neatlogic-sample/src/main/resources/language_zh.json"), "{}");
        assertValidationFails(pom, "模块语言资源路径不符合规范");
    }

    /** 为不同模块写入可复用同一 key 的双语资源。 */
    private void writePair(Path workspace, String module, String owner, String key) throws Exception {
        writeBundle(workspace, module, owner, "zh", "{\"" + key + "\":\"示例\"}");
        writeBundle(workspace, module, owner, "en", "{\"" + key + "\":\"Sample\"}");
    }

    /** 写入只包含目标模块的聚合 POM。 */
    private Path writeWebrootPom(Path workspace, String... modules) throws Exception {
        StringBuilder content = new StringBuilder("<project><modules>");
        for (String module : modules) {
            content.append("<module>../").append(module).append("</module>");
            Files.createDirectories(workspace.resolve(module));
        }
        content.append("</modules></project>");
        Path pom = workspace.resolve("neatlogic-webroot/pom.xml");
        Files.createDirectories(pom.getParent());
        Files.writeString(pom, content, StandardCharsets.UTF_8);
        return pom;
    }

    /** 写入符合模块资源路径约定的语言文件。 */
    private void writeBundle(Path workspace, String module, String owner, String language, String content)
            throws Exception {
        Path directory = workspace.resolve(module + "/src/main/resources/neatlogic/resources/" + owner + "/i18n");
        Files.createDirectories(directory);
        Files.writeString(directory.resolve("language_" + language + ".json"), content, StandardCharsets.UTF_8);
    }

    /** 断言入口校验失败且包含可定位原因。 */
    private void assertValidationFails(Path pom, String expectedMessage) {
        ModuleInitRuntimeException ex = assertThrows(ModuleInitRuntimeException.class,
                () -> ModuleI18nBuildValidator.validatePom(pom));
        assertTrue(ex.getMessage(), ex.getMessage().contains(expectedMessage));
    }
}
