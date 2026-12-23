package neatlogic.framework.documentonline.util;

import neatlogic.framework.documentonline.dto.DocumentOnlineDirectoryVo;
import neatlogic.framework.documentonline.exception.DocumentOnlineFilePathDuplicateException;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class DocumentOnlineManagerTest {
    private static final String DOCUMENTS = "neatlogic/resources/test/documentonline/help/";

    @Rule
    public final TemporaryFolder temporaryFolder = new TemporaryFolder();

    /** 独立 JVM 隔离临时索引，并确保退出进程的回归不会中断整个测试套件。 */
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
