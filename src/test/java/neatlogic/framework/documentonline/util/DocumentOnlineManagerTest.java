package neatlogic.framework.documentonline.util;

import com.alibaba.fastjson.JSONObject;
import neatlogic.framework.common.config.Config;
import neatlogic.framework.documentonline.dto.DocumentOnlineDirectoryVo;
import neatlogic.framework.documentonline.exception.DocumentOnlineFilePathDuplicateException;
import neatlogic.framework.exception.core.ApiRuntimeException;
import neatlogic.framework.exception.file.UploadFileFailedException;
import neatlogic.framework.file.core.FileStorageMediumFactory;
import neatlogic.framework.file.core.IFileStorageHandler;
import neatlogic.module.framework.file.handler.LocalFileSystemHandler;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.Term;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.Assert.*;

public class DocumentOnlineManagerTest {
    private static final String DOCUMENTS = "neatlogic/resources/test/documentonline/help/";

    @Rule
    public final TemporaryFolder temporaryFolder = new TemporaryFolder();

    /** 创建可区分新旧内容的文档包。 */
    private byte[] createJar(int content) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (JarOutputStream jar = new JarOutputStream(bytes)) {
            jar.putNextEntry(new JarEntry(DOCUMENTS + "guide.md"));
            jar.write(content);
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
        // 只修改中央目录的 CRC，验证能打开的损坏包也会被拒绝。
        byte[] damaged = createJar(2);
        for (int i = 0; i < damaged.length - 16; i++) {
            if (damaged[i] == 'P' && damaged[i + 1] == 'K' && damaged[i + 2] == 1 && damaged[i + 3] == 2) {
                damaged[i + 16] ^= 1;
                break;
            }
        }
        assertThrows(UploadFileFailedException.class, () -> importJar(new MockMultipartFile("file", filename, null, damaged), local));
        assertArrayEquals(original, Files.readAllBytes(target));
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
        Path first = temporaryFolder.newFolder("first").toPath();
        Path second = temporaryFolder.newFolder("second").toPath();
        Files.writeString(Files.createDirectories(first.resolve(DOCUMENTS)).resolve("guide.md"), "guide");
        Files.writeString(Files.createDirectories(second.resolve(DOCUMENTS)).resolve("intro.md"), "intro");

        String classPath = first + File.pathSeparator + second + File.pathSeparator
                + System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Path args = temporaryFolder.newFile("java.args").toPath();
        Files.writeString(args, "-cp \"" + classPath.replace("\\", "/") + "\"");
        Path output = temporaryFolder.newFile("output.log").toPath();
        Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.io.tmpdir=" + temporaryFolder.getRoot(), "-Dfile.encoding=UTF-8", "@" + args,
                DocumentOnlineManagerTest.class.getName(), second.toString())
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
        DocumentOnlineManager.LoadDocumentsWithinWar();
        DocumentOnlineDirectoryVo root = DocumentOnlineManager.getDocumentOnlineDirectoryRoot();
        assertNotNull(DocumentOnlineManager.getDocumentOnlineDirectoryByFilePath(DOCUMENTS + "guide.md"));
        assertNotNull(DocumentOnlineManager.getDocumentOnlineDirectoryByFilePath(DOCUMENTS + "intro.md"));
        try (Directory directory = FSDirectory.open(Path.of(DocumentOnlineManager.INDEX_DIRECTORY));
             DirectoryReader reader = DirectoryReader.open(directory)) {
            assertTrue(reader.numDocs() >= 2);
            // 第一批资源可正常采集，第二批扫描不存在的 JAR 时必须中止本次加载。
            Path second = Path.of(args[0]);
            Path newFile = Files.writeString(second.resolve(DOCUMENTS + "new.md"), "new");
            String missingJar = "jar:" + second.resolve("missing.jar").toUri() + "!/neatlogic/**/*.md";
            ApiRuntimeException failure = assertThrows(ApiRuntimeException.class, () ->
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
}
