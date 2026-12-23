package neatlogic.framework.documentonline.util;

import com.alibaba.fastjson.JSONObject;
import neatlogic.framework.common.config.Config;
import neatlogic.framework.documentonline.dto.DocumentOnlineDirectoryVo;
import neatlogic.framework.documentonline.exception.DocumentOnlineDirectoryCreateFailedException;
import neatlogic.framework.documentonline.exception.DocumentOnlineFilePathDuplicateException;
import neatlogic.framework.documentonline.exception.DocumentOnlineIndexBuildFailedException;
import neatlogic.framework.documentonline.exception.DocumentOnlineJarSyncFailedException;
import neatlogic.framework.documentonline.exception.DocumentOnlineResourceCollectFailedException;
import neatlogic.framework.exception.file.UploadFileFailedException;
import neatlogic.framework.file.core.FileStorageMediumFactory;
import neatlogic.framework.file.core.IFileStorageHandler;
import neatlogic.module.framework.file.handler.LocalFileSystemHandler;
import neatlogic.module.framework.startup.DocumentOnlineInitializeIndexHandler;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.Term;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;
import org.apache.lucene.store.Lock;
import org.apache.lucene.store.LockObtainFailedException;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.Assert.*;

public class DocumentOnlineManagerTest {
    private static final String DOCUMENTS = "neatlogic/resources/test/documentonline/help/";

    // 使用构建目录，避免系统临时路径中的 # 被解析为 JAR URL 的片段标识。
    @Rule
    public final TemporaryFolder temporaryFolder = new TemporaryFolder(new File("target").getAbsoluteFile());

    /** 创建可区分新旧内容的文档包。 */
    private byte[] createJar(int content) throws IOException {
        return createJar("guide.md", new byte[]{(byte) content});
    }

    /** 用不同文件名区分社区版和商业版文档，便于核对删除后的索引。 */
    private static byte[] createJar(String name, byte[] content) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (JarOutputStream jar = new JarOutputStream(bytes)) {
            jar.putNextEntry(new JarEntry(DOCUMENTS + name));
            jar.write(content);
            // 与实际文档包一致，提供 Spring 扫描所需的目录条目。
            jar.putNextEntry(new JarEntry("neatlogic/"));
        }
        return bytes.toByteArray();
    }

    /** 仅在单次导入期间使用临时数据目录和测试存储，结束后还原框架配置。 */
    @SuppressWarnings("unchecked")
    private JSONObject importJar(MockMultipartFile upload, IFileStorageHandler handler) throws Exception {
        Object previousHome = ReflectionTestUtils.getField(Config.class, "DATA_HOME");
        Object previousName = ReflectionTestUtils.getField(Config.class, "FILE_HANDLER");
        Map<String, IFileStorageHandler> handlers = (Map<String, IFileStorageHandler>)
                ReflectionTestUtils.getField(FileStorageMediumFactory.class, "componentMap");
        String name = handler.getName();
        IFileStorageHandler previousHandler = handlers.put(name, handler);
        try {
            ReflectionTestUtils.setField(Config.class, "DATA_HOME", temporaryFolder.getRoot().getPath());
            ReflectionTestUtils.setField(Config.class, "FILE_HANDLER", name);
            return DocumentOnlineManager.importJar(upload);
        } finally {
            ReflectionTestUtils.setField(Config.class, "DATA_HOME", previousHome);
            ReflectionTestUtils.setField(Config.class, "FILE_HANDLER", previousName);
            if (previousHandler == null) {
                handlers.remove(name);
            } else {
                handlers.put(name, previousHandler);
            }
            // 成功和失败都不能留下暂存文件。
            assertArrayEquals(new String[]{DocumentOnlineManager.OUTSIDE_WAR_DOCUMENTS_ONLINE_JARS}, temporaryFolder.getRoot().list());
        }
    }

    /** 首次导入和覆盖均保留原有路径及 exists 字段语义，两个版本独立保存。 */
    @Test
    public void importAndReplaceBothDocumentJars() throws Exception {
        LocalFileSystemHandler local = new LocalFileSystemHandler();
        for (String name : new String[]{"neatlogic-document-online", "neatlogic-document-online-commercial"}) {
            String filename = name + "-1.0.jar";
            String target = temporaryFolder.getRoot() + File.separator + "documentOnlineJars/" + name + ".jar";
            JSONObject first = importJar(new MockMultipartFile("file", filename, "application/zip", createJar(1)), local);
            assertFalse(first.containsKey("exists"));
            assertEquals("file:" + target, first.getString("path"));
            byte[] replacement = createJar(2);
            JSONObject second = importJar(new MockMultipartFile("file", filename, "application/zip", replacement), local);
            assertTrue(second.getBooleanValue("exists"));
            assertEquals(first.getString("path"), second.getString("path"));
            assertArrayEquals(replacement, Files.readAllBytes(Path.of(target)));
        }
    }

    /** 上传中断、空包、截断及损坏内容均不能破坏已有文件。 */
    @Test
    public void failedUploadPreservesOriginalJar() throws Exception {
        String filename = "neatlogic-document-online.jar";
        LocalFileSystemHandler local = new LocalFileSystemHandler();
        byte[] original = createJar(1);
        Path target = Files.write(temporaryFolder.newFolder("documentOnlineJars").toPath().resolve(filename), original);
        MockMultipartFile interrupted = new MockMultipartFile("file", filename, "application/zip", createJar(2)) {
            @Override
            public InputStream getInputStream() {
                // 模拟读取部分数据后连接中断。
                return new InputStream() {
                    private boolean started;

                    @Override
                    public int read() throws IOException {
                        if (started) {
                            throw new IOException("上传中断");
                        }
                        started = true;
                        return 1;
                    }
                };
            }
        };
        assertThrows(IOException.class, () -> importJar(interrupted, local));
        assertThrows(UploadFileFailedException.class, () -> importJar(new MockMultipartFile("file", filename, null, new byte[0]), local));
        byte[] truncated = Arrays.copyOf(original, original.length / 2);
        assertThrows(IOException.class, () -> importJar(new MockMultipartFile("file", filename, null, truncated), local));
        // 验证能打开的损坏包也会被拒绝。
        byte[] damaged = createDamagedJar();
        assertThrows(UploadFileFailedException.class, () -> importJar(new MockMultipartFile("file", filename, null, damaged), local));
        assertArrayEquals(original, Files.readAllBytes(target));
    }

    /** 只修改中央目录的 CRC，模拟可以扫描但内容校验失败的外置包。 */
    private byte[] createDamagedJar() throws IOException {
        byte[] damaged = createJar(2);
        for (int i = 0; i < damaged.length - 16; i++) {
            if (damaged[i] == 'P' && damaged[i + 1] == 'K' && damaged[i + 2] == 1 && damaged[i + 3] == 2) {
                damaged[i + 16] ^= 1;
                break;
            }
        }
        return damaged;
    }

    /** 使用非空目录模拟无法原子替换的目标，验证失败时不删除原目标。 */
    @Test
    public void failedMovePreservesTarget() throws Exception {
        String name = "neatlogic-document-online.jar";
        Path target = temporaryFolder.newFolder("documentOnlineJars", name).toPath();
        Path marker = Files.writeString(target.resolve("marker"), "original");
        MockMultipartFile upload = new MockMultipartFile("file", name, null, createJar(2));
        assertThrows(IOException.class, () -> importJar(upload, new LocalFileSystemHandler()));
        assertEquals("original", Files.readString(marker));
    }

    /** 模拟远端读取完整文件后失败或返回空路径，禁止删除远端旧对象或回退覆盖本地缓存。 */
    @Test
    public void remoteFailurePreservesLocalCache() throws Exception {
        String name = "neatlogic-document-online-commercial.jar";
        byte[] original = createJar(1);
        Path target = Files.write(temporaryFolder.newFolder("documentOnlineJars").toPath().resolve(name), original);
        byte[] replacement = createJar(2);
        MockMultipartFile upload = new MockMultipartFile("file", name, null, replacement);
        for (boolean reject : new boolean[]{true, false}) {
            IFileStorageHandler remote = new LocalFileSystemHandler() {
                @Override
                public String getName() {
                    return "RUSTFS";
                }

                @Override
                public boolean isExit(String path) {
                    return true;
                }

                @Override
                public void deleteData(String path) {
                    fail("不能预先删除远端旧包");
                }

                @Override
                public String saveData(InputStream stream, String contentType, String path) throws IOException {
                    assertArrayEquals(replacement, stream.readAllBytes());
                    if (reject) {
                        throw new IOException("远端写入失败");
                    }
                    return null;
                }
            };
            Class<? extends Exception> expected = reject ? IOException.class : UploadFileFailedException.class;
            assertThrows(expected, () -> importJar(upload, remote));
            assertArrayEquals(original, Files.readAllBytes(target));
        }
    }

    /** 在独立 JVM 中验证资源扫描失败和路径重复均不会覆盖已发布的目录及索引。 */
    @Test
    public void duplicatePathPreservesPublishedDirectoryAndIndex() throws Exception {
        runIndexTest("scan");
    }

    /** 写锁冲突不能发布空目录，释放锁后应能正常重建。 */
    @Test
    public void lockedIndexPreservesPublishedDirectoryAndIndex() throws Exception {
        runIndexTest("locked");
    }

    /** 第二篇文档读取失败时，第一篇的写入和旧索引的删除都应回滚。 */
    @Test
    public void failedReadRollsBackPartialIndex() throws Exception {
        runIndexTest("read");
    }

    /** 有效外置包应优先使用，后续加载失败也不能覆盖已发布的目录和索引。 */
    @Test
    public void validExternalDocumentsSurviveReloadFailure() throws Exception {
        runIndexTest("auto-valid");
    }

    /** 使用普通文件占用父目录路径，验证创建失败时的异常类型和目标路径。 */
    @Test
    public void directoryCreationFailureReportsTargetPath() throws Exception {
        File parent = temporaryFolder.newFile("blocked");
        Object previousHome = ReflectionTestUtils.getField(Config.class, "DATA_HOME");
        try {
            ReflectionTestUtils.setField(Config.class, "DATA_HOME", parent.getPath());
            DocumentOnlineDirectoryCreateFailedException error = assertThrows(
                    DocumentOnlineDirectoryCreateFailedException.class, () -> DocumentOnlineManager.LoadDocumentsOutsideWar(false));
            assertTrue(error.getMessage(), error.getMessage().contains(
                    new File(parent, DocumentOnlineManager.OUTSIDE_WAR_DOCUMENTS_ONLINE_JARS).getPath()));
        } finally {
            // 恢复数据目录，避免影响其他加载测试。
            ReflectionTestUtils.setField(Config.class, "DATA_HOME", previousHome);
        }
    }

    /** 没有外置包时仍加载内置文档。 */
    @Test
    public void missingJarFallsBackToBuiltInDocuments() throws Exception {
        runIndexTest("auto-missing");
    }

    /** 只有清单的包会返回扫描路径，但没有生成文档目录。 */
    @Test
    public void jarWithoutMarkdownFallsBackToBuiltInDocuments() throws Exception {
        runIndexTest("auto-empty");
    }

    /** 可以扫描到 Markdown 但 CRC 不匹配时仍应回退。 */
    @Test
    public void damagedContentFallsBackToBuiltInDocuments() throws Exception {
        runIndexTest("auto-crc");
    }

    /** 多个包中有一个损坏时不能发布部分外置文档。 */
    @Test
    public void damagedJarPreventsPartialExternalIndex() throws Exception {
        runIndexTest("auto-mixed");
    }

    /** 外置包损坏且内置文档路径重复时，内置加载异常必须继续抛出。 */
    @Test
    public void builtInFailureIsReportedAfterFallback() throws Exception {
        runIndexTest("auto-duplicate");
    }

    /** 同一进程内连续加载相同长度的不同正文，并排除远端已经删除的包。 */
    @Test
    public void remoteChangesRefreshCachedDocuments() throws Exception {
        runIndexTest("auto-remote");
    }

    /** 远端已删除的缓存不能参与首次加载，访问或下载失败也不能破坏旧版本。 */
    @Test
    public void remoteFailurePreservesCachedDocuments() throws Exception {
        runIndexTest("auto-remote-failure");
    }

    /** 各场景复用独立 JVM 的启动逻辑，避免共用索引和全局目录。 */
    private void runIndexTest(String scenario) throws Exception {
        Path first = temporaryFolder.newFolder("first").toPath();
        Path second = temporaryFolder.newFolder("second").toPath();
        Files.writeString(Files.createDirectories(first.resolve(DOCUMENTS)).resolve("guide.md"), "guide");
        Files.writeString(Files.createDirectories(second.resolve(DOCUMENTS)).resolve("intro.md"), "intro");

        // 在独立的数据目录中准备外置包，内置文档通过类路径提供。
        if (scenario.startsWith("auto-")) {
            Path jars = temporaryFolder.newFolder(DocumentOnlineManager.OUTSIDE_WAR_DOCUMENTS_ONLINE_JARS).toPath();
            Path community = jars.resolve("neatlogic-document-online.jar");
            if ("auto-valid".equals(scenario) || "auto-mixed".equals(scenario)) {
                Files.write(community, createJar('X'));
            } else if ("auto-crc".equals(scenario)) {
                Files.write(community, createDamagedJar());
            } else if ("auto-empty".equals(scenario)) {
                try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(community))) {
                    // 保证资源扫描正常完成，仅缺少 Markdown 文件。
                    jar.putNextEntry(new JarEntry("neatlogic/"));
                    jar.putNextEntry(new JarEntry("META-INF/MANIFEST.MF"));
                    jar.write("Manifest-Version: 1.0\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }
            } else if ("auto-duplicate".equals(scenario)) {
                Files.writeString(second.resolve(DOCUMENTS + "guide.md"), "duplicate");
            }
            if ("auto-mixed".equals(scenario) || "auto-duplicate".equals(scenario)) {
                Files.writeString(jars.resolve("neatlogic-document-online-commercial.jar"), "broken");
            }
        }

        String classPath = first + File.pathSeparator + second + File.pathSeparator
                + System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Path args = temporaryFolder.newFile("java.args").toPath();
        Files.writeString(args, "-cp \"" + classPath.replace("\\", "/") + "\"");
        Path output = temporaryFolder.newFile("output.log").toPath();
        Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.io.tmpdir=" + temporaryFolder.getRoot(), "-Dfile.encoding=UTF-8", "@" + args,
                DocumentOnlineManagerTest.class.getName(), second.toString(), scenario)
                .redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS));
            assertEquals(Files.readString(output), 0, process.exitValue());
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    public static void main(String[] args) throws Exception {
        // 自动加载场景从空目录开始，避免提前加载内置文档掩盖回退失败。
        if (args[1].startsWith("auto-")) {
            verifyAutomaticLoad(args[1]);
            return;
        }
        DocumentOnlineManager.LoadDocumentsWithinWar();
        DocumentOnlineDirectoryVo root = DocumentOnlineManager.getDocumentOnlineDirectoryRoot();
        assertNotNull(DocumentOnlineManager.getDocumentOnlineDirectoryByFilePath(DOCUMENTS + "guide.md"));
        assertNotNull(DocumentOnlineManager.getDocumentOnlineDirectoryByFilePath(DOCUMENTS + "intro.md"));
        try (Directory directory = FSDirectory.open(Path.of(DocumentOnlineManager.INDEX_DIRECTORY));
             DirectoryReader reader = DirectoryReader.open(directory)) {
            assertTrue(reader.numDocs() >= 2);
            // 构建阶段的故障使用确切的文件路径，保证资源扫描先正常完成。
            Path second = Path.of(args[0]);
            Path newFile = Files.writeString(second.resolve(DOCUMENTS + "new.md"), "new");
            if (!"scan".equals(args[1])) {
                verifyFailedRebuild(args[1], root, directory, reader, newFile);
                return;
            }
            // 第一批资源可正常采集，第二批扫描不存在的 JAR 时必须中止本次加载。
            String missingJar = "jar:" + second.resolve("missing.jar").toUri() + "!/neatlogic/**/*.md";
            // 资源采集异常应保留原始读取错误。
            DocumentOnlineResourceCollectFailedException failure = assertThrows(DocumentOnlineResourceCollectFailedException.class, () ->
                    ReflectionTestUtils.invokeMethod(DocumentOnlineManager.class, "initializeIndex",
                            List.of(), List.of(newFile.toUri().toString(), missingJar), false));
            assertTrue(failure.getCause() instanceof IOException);
            // 原目录引用和索引版本不变，原来的两篇文档仍可检索。
            assertSame(root, DocumentOnlineManager.getDocumentOnlineDirectoryRoot());
            assertTrue(reader.isCurrent());
            assertEquals(1, reader.docFreq(new Term("filePath", DOCUMENTS + "guide.md")));
            assertEquals(1, reader.docFreq(new Term("filePath", DOCUMENTS + "intro.md")));
            assertEquals(0, reader.docFreq(new Term("filePath", DOCUMENTS + "new.md")));

            // 重复路径仍抛出专用异常。
            String duplicate = DOCUMENTS + "guide.md";
            Files.writeString(Path.of(args[0]).resolve(duplicate), "duplicate");
            DocumentOnlineFilePathDuplicateException error = assertThrows(
                    DocumentOnlineFilePathDuplicateException.class, DocumentOnlineManager::LoadDocumentsWithinWar);
            assertTrue(error.getMessage(), error.getMessage().contains(duplicate));
            assertSame(root, DocumentOnlineManager.getDocumentOnlineDirectoryRoot());
            assertTrue(reader.isCurrent());
        }
    }

    /** 在子进程中使用独立存储，同时核对文档树和实际提交的索引。 */
    @SuppressWarnings("unchecked")
    private static void verifyAutomaticLoad(String scenario) throws Exception {
        String home = System.getProperty("java.io.tmpdir");
        LocalFileSystemHandler local = new LocalFileSystemHandler();
        ReflectionTestUtils.setField(Config.class, "DATA_HOME", home);
        ReflectionTestUtils.setField(Config.class, "FILE_HANDLER", local.getName());
        Map<String, IFileStorageHandler> handlers = (Map<String, IFileStorageHandler>)
                ReflectionTestUtils.getField(FileStorageMediumFactory.class, "componentMap");
        handlers.put(local.getName(), local);
        // 远端场景使用内存存储，与磁盘缓存分开控制。
        if (scenario.startsWith("auto-remote")) {
            RemoteDocuments remote = new RemoteDocuments();
            handlers.put(remote.getName(), remote);
            ReflectionTestUtils.setField(Config.class, "FILE_HANDLER", remote.getName());
            verifyRemoteLoad(remote, Path.of(home), "auto-remote-failure".equals(scenario));
            return;
        }
        if ("auto-duplicate".equals(scenario)) {
            // 启用回退时仍须向调用方报告内置文档的重复路径。
            assertThrows(DocumentOnlineFilePathDuplicateException.class, () -> DocumentOnlineManager.LoadDocumentsOutsideWar(true));
            return;
        }
        // CRC 校验失败已有专用异常，不应被同步异常再次包装。
        if ("auto-crc".equals(scenario)) {
            assertThrows(UploadFileFailedException.class, () -> DocumentOnlineManager.LoadDocumentsOutsideWar(false));
        }
        // 手动加载无正文的包只返回扫描信息，不触发内置文档回退。
        if ("auto-empty".equals(scenario)) {
            JSONObject result = DocumentOnlineManager.LoadDocumentsOutsideWar(false);
            assertFalse(result.isEmpty());
            assertFalse(result.containsKey("DOCUMENT_ONLINE_DIRECTORY_ROOT"));
            assertTrue(DocumentOnlineManager.getDocumentOnlineDirectoryRoot().getChildren().isEmpty());
        }
        if ("auto-mixed".equals(scenario)) {
            // 无可用目录时，手动加载损坏包必须报错，无参调用应直接返回内置目录。
            assertThrows(DocumentOnlineJarSyncFailedException.class, () -> DocumentOnlineManager.LoadDocumentsOutsideWar(false));
            assertTrue(DocumentOnlineManager.getDocumentOnlineDirectoryRoot().getChildren().isEmpty());
            JSONObject result = DocumentOnlineManager.LoadDocumentsOutsideWar();
            assertSame(DocumentOnlineManager.getDocumentOnlineDirectoryRoot(), result.get("DOCUMENT_ONLINE_DIRECTORY_ROOT"));
        } else {
            // 其余场景通过实际启动入口验证默认回退行为。
            assertEquals(1, new DocumentOnlineInitializeIndexHandler().executeForAllTenant());
        }
        DocumentOnlineDirectoryVo root = DocumentOnlineManager.getDocumentOnlineDirectoryRoot();
        assertNotNull(DocumentOnlineManager.getDocumentOnlineDirectoryByFilePath(DOCUMENTS + "guide.md"));
        try (Directory directory = FSDirectory.open(Path.of(DocumentOnlineManager.INDEX_DIRECTORY));
             DirectoryReader reader = DirectoryReader.open(directory)) {
            if ("auto-valid".equals(scenario)) {
                assertNull(DocumentOnlineManager.getDocumentOnlineDirectoryByFilePath(DOCUMENTS + "intro.md"));
                assertEquals(1, reader.numDocs());
                assertEquals("X", reader.document(0).get("content"));
                // 模拟另一个外置包损坏，手动加载必须报错，自动加载应保留原版本。
                Files.writeString(Path.of(home, DocumentOnlineManager.OUTSIDE_WAR_DOCUMENTS_ONLINE_JARS,
                        "neatlogic-document-online-commercial.jar"), "broken");
                assertThrows(DocumentOnlineJarSyncFailedException.class, () -> DocumentOnlineManager.LoadDocumentsOutsideWar(false));
                // 返回非空的原目录，避免 AI 调用方再次加载内置文档并覆盖原索引。
                JSONObject result = DocumentOnlineManager.LoadDocumentsOutsideWar();
                assertSame(root, result.get("DOCUMENT_ONLINE_DIRECTORY_ROOT"));
                assertSame(root, DocumentOnlineManager.getDocumentOnlineDirectoryRoot());
                assertTrue(reader.isCurrent());
            } else {
                // intro.md 仅存在于内置文档，必须同时出现在目录和索引中。
                assertNotNull(DocumentOnlineManager.getDocumentOnlineDirectoryByFilePath(DOCUMENTS + "intro.md"));
                assertEquals(1, reader.docFreq(new Term("filePath", DOCUMENTS + "intro.md")));
                assertEquals(1, reader.docFreq(new Term("filePath", DOCUMENTS + "guide.md")));
            }
        }
    }

    /** 模拟两个固定路径的远端 JAR，支持存在性查询失败和下载中断。 */
    private static class RemoteDocuments extends LocalFileSystemHandler {
        private byte[] community;
        private byte[] commercial;
        private boolean unavailable;
        private boolean interrupted;

        @Override
        public String getName() {
            return "RUSTFS";
        }

        private byte[] content(String path) {
            return path.endsWith("-commercial.jar") ? commercial : community;
        }

        @Override
        public boolean isExit(String path) throws IOException {
            if (unavailable) {
                throw new IOException("远端不可用");
            }
            return content(path) != null;
        }

        @Override
        public long getDataLength(String path) {
            return content(path).length;
        }

        @Override
        public InputStream getData(String path) {
            if (interrupted) {
                // 已写入部分数据后中断。
                return new InputStream() {
                    private int remaining = 8;

                    @Override
                    public int read() throws IOException {
                        if (remaining-- <= 0) {
                            throw new IOException("下载中断");
                        }
                        return 1;
                    }
                };
            }
            return new ByteArrayInputStream(content(path));
        }
    }

    /** 通过实际加载入口检查缓存、目录及重新打开的 Lucene 索引。 */
    private static void verifyRemoteLoad(RemoteDocuments remote, Path home, boolean failure) throws Exception {
        Path cache = home.resolve(DocumentOnlineManager.OUTSIDE_WAR_DOCUMENTS_ONLINE_JARS)
                .resolve("neatlogic-document-online.jar");
        byte[] first = createJar("guide.md", new byte[]{'A'});
        if (failure) {
            // 本地有旧包但远端已删除，首次加载必须使用内置文档。
            Files.write(cache, first);
            DocumentOnlineManager.LoadDocumentsOutsideWar();
            assertNotNull(DocumentOnlineManager.getDocumentOnlineDirectoryByFilePath(DOCUMENTS + "intro.md"));
        }
        remote.community = first;
        DocumentOnlineManager.LoadDocumentsOutsideWar(false);
        assertArrayEquals(first, Files.readAllBytes(cache));
        if (failure) {
            DocumentOnlineDirectoryVo root = DocumentOnlineManager.getDocumentOnlineDirectoryRoot();
            try (Directory directory = FSDirectory.open(Path.of(DocumentOnlineManager.INDEX_DIRECTORY));
                 DirectoryReader reader = DirectoryReader.open(directory)) {
                // 查询失败、下载中断和损坏包均须保留旧缓存、目录和索引。
                remote.unavailable = true;
                // 同步异常应保留存储处理器抛出的原始异常。
                DocumentOnlineJarSyncFailedException error = assertThrows(DocumentOnlineJarSyncFailedException.class,
                        () -> DocumentOnlineManager.LoadDocumentsOutsideWar(false));
                assertTrue(error.getCause() instanceof IOException);
                assertEquals("远端不可用", error.getCause().getMessage());
                remote.unavailable = false;
                remote.interrupted = true;
                assertThrows(DocumentOnlineJarSyncFailedException.class, () -> DocumentOnlineManager.LoadDocumentsOutsideWar(false));
                remote.interrupted = false;
                remote.community = new byte[]{1, 2, 3};
                assertThrows(DocumentOnlineJarSyncFailedException.class, () -> DocumentOnlineManager.LoadDocumentsOutsideWar(false));
                assertSame(root, DocumentOnlineManager.LoadDocumentsOutsideWar().get("DOCUMENT_ONLINE_DIRECTORY_ROOT"));
                // 远端全部删除后不从缓存重建，自动加载仍保留已发布的目录和索引。
                remote.community = null;
                assertTrue(DocumentOnlineManager.LoadDocumentsOutsideWar(false).isEmpty());
                assertSame(root, DocumentOnlineManager.LoadDocumentsOutsideWar().get("DOCUMENT_ONLINE_DIRECTORY_ROOT"));
                assertTrue(reader.isCurrent());
                assertArrayEquals(first, Files.readAllBytes(cache));
            }
        } else {
            // 同大小不同内容必须切换正文，内容不变则保留缓存文件时间。
            remote.community = createJar("guide.md", new byte[]{'B'});
            assertEquals(first.length, remote.community.length);
            DocumentOnlineManager.LoadDocumentsOutsideWar(false);
            try (Directory directory = FSDirectory.open(Path.of(DocumentOnlineManager.INDEX_DIRECTORY));
                 DirectoryReader reader = DirectoryReader.open(directory)) {
                assertEquals("B", reader.document(0).get("content"));
            }
            assertArrayEquals(remote.community, Files.readAllBytes(cache));
            Files.setLastModifiedTime(cache, FileTime.fromMillis(1000000000000L));
            FileTime modified = Files.getLastModifiedTime(cache);
            remote.commercial = createJar("extra.md", new byte[]{'C'});
            DocumentOnlineManager.LoadDocumentsOutsideWar(false);
            assertEquals(modified, Files.getLastModifiedTime(cache));
            assertNotNull(DocumentOnlineManager.getDocumentOnlineDirectoryByFilePath(DOCUMENTS + "extra.md"));
            // 删除商业包并改变社区包长度，旧文档不能再次进入目录或索引。
            remote.commercial = null;
            remote.community = createJar("guide.md", new byte[]{'N', 'e', 'w'});
            DocumentOnlineManager.LoadDocumentsOutsideWar(false);
            assertNull(DocumentOnlineManager.getDocumentOnlineDirectoryByFilePath(DOCUMENTS + "extra.md"));
            try (Directory directory = FSDirectory.open(Path.of(DocumentOnlineManager.INDEX_DIRECTORY));
                 DirectoryReader reader = DirectoryReader.open(directory)) {
                assertEquals(1, reader.numDocs());
                assertEquals("New", reader.document(0).get("content"));
            }
        }
        // 成功和失败都不能遗留下载暂存文件。
        try (java.util.stream.Stream<Path> files = Files.list(home)) {
            assertFalse(files.anyMatch(path -> path.getFileName().toString().endsWith(".tmp")));
        }
    }

    /** 验证写入器打开失败或部分写入后失败时，内存目录与磁盘索引都保留原版本。 */
    private static void verifyFailedRebuild(String scenario, DocumentOnlineDirectoryVo root, Directory directory,
                                            DirectoryReader reader, Path newFile) throws Exception {
        String path = newFile.toUri().toString();
        if ("locked".equals(scenario)) {
            // 预先占用 Lucene 写锁，使新写入器无法打开。
            try (Lock lock = directory.obtainLock(IndexWriter.WRITE_LOCK_NAME)) {
                // 索引构建异常应保留写锁冲突原因。
                DocumentOnlineIndexBuildFailedException failure = assertThrows(DocumentOnlineIndexBuildFailedException.class, () ->
                        ReflectionTestUtils.invokeMethod(DocumentOnlineManager.class, "initializeIndex",
                                List.of(), List.of(path), false));
                assertTrue(failure.getCause() instanceof LockObtainFailedException);
            }
        } else {
            // 精确路径在读取文件内容时才报错，此时已经写入第一篇文档。
            String missing = newFile.resolveSibling("missing.md").toUri().toString();
            // 写入阶段读取文件失败也属于索引构建异常。
            DocumentOnlineIndexBuildFailedException failure = assertThrows(DocumentOnlineIndexBuildFailedException.class, () ->
                    ReflectionTestUtils.invokeMethod(DocumentOnlineManager.class, "initializeIndex",
                            List.of(), List.of(path, missing), false));
            assertTrue(failure.getCause() instanceof IOException);
            assertTrue(failure.getCause().getMessage().contains("missing.md"));
        }
        // 重新打开磁盘索引，防止仅检查旧读者的快照而漏掉部分提交。
        assertSame(root, DocumentOnlineManager.getDocumentOnlineDirectoryRoot());
        assertTrue(reader.isCurrent());
        try (DirectoryReader current = DirectoryReader.open(directory)) {
            assertEquals(reader.numDocs(), current.numDocs());
            assertEquals(1, current.docFreq(new Term("filePath", DOCUMENTS + "guide.md")));
            assertEquals(1, current.docFreq(new Term("filePath", DOCUMENTS + "intro.md")));
            assertEquals(0, current.docFreq(new Term("filePath", DOCUMENTS + "new.md")));
        }

        // 故障消除后重新构建，确认写锁已释放，目录和索引均切换到新文档。
        ReflectionTestUtils.invokeMethod(DocumentOnlineManager.class, "initializeIndex", List.of(), List.of(path), false);
        assertNotSame(root, DocumentOnlineManager.getDocumentOnlineDirectoryRoot());
        assertNotNull(DocumentOnlineManager.getDocumentOnlineDirectoryByFilePath(DOCUMENTS + "new.md"));
        assertNull(DocumentOnlineManager.getDocumentOnlineDirectoryByFilePath(DOCUMENTS + "guide.md"));
        try (DirectoryReader updated = DirectoryReader.open(directory)) {
            assertEquals(1, updated.numDocs());
            assertEquals("new", updated.document(0).get("content"));
            assertEquals(DOCUMENTS + "new.md", updated.document(0).get("filePath"));
        }
    }
}
