package consulo.webservice;

import com.fasterxml.jackson.databind.ObjectMapper;
import consulo.hub.backend.impl.WorkDirectoryServiceImpl;
import consulo.hub.backend.repository.PlatformDeployService;
import consulo.hub.backend.repository.PlatformDeploySessionState;
import consulo.hub.backend.repository.PluginDeployService;
import consulo.hub.backend.repository.analyzer.PluginAnalyzerServiceImpl;
import consulo.hub.backend.repository.analyzer.builtin.BuiltinPluginAnalyzerRunnerFactory;
import consulo.hub.backend.repository.impl.store.neww.NewRepositoryChannelsService;
import consulo.hub.shared.repository.PluginChannel;
import consulo.hub.shared.repository.PluginNode;
import consulo.hub.shared.repository.util.RepositoryUtil;
import consulo.webservice.stub.StubGithubReleaseServiceImpl;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.springframework.core.task.TaskExecutor;
import org.springframework.util.FileSystemUtils;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * @author VISTALL
 * @since 2026-12-03
 */
public class PlatformDeploySessionTest extends Assert {
    private static final int BUILD = 4700;

    private Path myTempDir;
    private WorkDirectoryServiceImpl myWorkDirectoryService;
    private NewRepositoryChannelsService myChannelsService;
    private PluginDeployService myPluginDeployService;
    private StubGithubReleaseServiceImpl myGithubReleaseService;
    private ObjectMapper myObjectMapper;
    private PlatformDeployService myService;

    @Before
    public void before() throws Exception {
        myTempDir = Files.createTempDirectory("platformDeploySessionTest");

        myWorkDirectoryService = new WorkDirectoryServiceImpl(myTempDir.toAbsolutePath().toString());
        myWorkDirectoryService.init();

        SyncTempFileServiceImpl tempFileService = new SyncTempFileServiceImpl(myWorkDirectoryService);
        tempFileService.init();

        myChannelsService = new NewRepositoryChannelsService(myWorkDirectoryService, tempFileService, Runnable::run);
        myChannelsService.init();

        myObjectMapper = new ObjectMapper();
        myGithubReleaseService = new StubGithubReleaseServiceImpl();

        PluginAnalyzerServiceImpl pluginAnalyzerService = new PluginAnalyzerServiceImpl(tempFileService, new BuiltinPluginAnalyzerRunnerFactory(myObjectMapper));

        myPluginDeployService = new PluginDeployService(tempFileService, pluginAnalyzerService, myObjectMapper, new StubPluginHistoryServiceImpl(), myChannelsService, myGithubReleaseService);

        myService = newService();
    }

    @After
    public void after() throws IOException {
        FileSystemUtils.deleteRecursively(myTempDir);
    }

    @Test
    public void testFullFlow() throws Exception {
        UUID uuid = myService.beginSession(null, null, BUILD, PluginChannel.nightly);

        upload(uuid, "consulo.dist.linux64.tar.gz");
        upload(uuid, "consulo.dist.mac64.raw.tar.gz");
        upload(uuid, "consulo.dist.macA64.raw.tar.gz");

        myService.finishUpload(uuid);

        assertEquals(PlatformDeploySessionState.SIGNING, state(uuid).get("state"));
        assertEquals(BUILD + " " + uuid + "\n", myGithubReleaseService.lastRepositoryFileContent);
        assertEquals(Set.of("consulo.dist.mac64.raw", "consulo.dist.macA64.raw"), state(uuid).get("rawIds"));

        Path raw = myService.signDownload(uuid, "consulo.dist.mac64.raw");
        assertEquals("consulo.dist.mac64.raw.tar.gz", Files.readString(raw));

        signUpload(uuid, "consulo.dist.mac64.tar.gz");
        signUpload(uuid, "consulo.dist.mac64.dmg.dmg");
        signUpload(uuid, "consulo.dist.macA64.tar.gz");

        assertEquals(PlatformDeploySessionState.SIGNING, state(uuid).get("state"));
        assertEquals(Set.of("consulo.dist.macA64.dmg"), state(uuid).get("missingSignedIds"));

        signUpload(uuid, "consulo.dist.macA64.dmg.dmg");

        assertEquals(PlatformDeploySessionState.SIGNED, state(uuid).get("state"));

        myService.close(uuid);

        assertEquals(PlatformDeploySessionState.PUBLISHED, state(uuid).get("state"));

        for (String id : List.of("consulo.dist.linux64", "consulo.dist.mac64", "consulo.dist.mac64.dmg", "consulo.dist.macA64", "consulo.dist.macA64.dmg")) {
            assertNotNull(id, published(id));
        }
        assertNull(published("consulo.dist.mac64.raw"));
        assertNull(published("consulo.dist.macA64.raw"));

        assertEquals("consulo.dist.mac64.tar.gz", Files.readString(published("consulo.dist.mac64").targetPath));

        try (var stream = Files.list(sessionsDir().resolve(uuid.toString()))) {
            assertEquals(List.of("session.json"), stream.map(it -> it.getFileName().toString()).toList());
        }

        UUID next = myService.beginSession(null, null, BUILD + 1, PluginChannel.nightly);
        assertNotNull(next);
        assertNull(myService.getStateInfo(uuid));
    }

    @Test
    public void testNothingToSign() throws Exception {
        UUID uuid = myService.beginSession(null, null, BUILD, PluginChannel.nightly);

        upload(uuid, "consulo.dist.linux64.tar.gz");

        myService.finishUpload(uuid);

        assertEquals(PlatformDeploySessionState.SIGNED, state(uuid).get("state"));
        assertNull(myGithubReleaseService.lastRepositoryFileContent);

        myService.close(uuid);

        assertEquals(PlatformDeploySessionState.PUBLISHED, state(uuid).get("state"));
        assertNotNull(published("consulo.dist.linux64"));
    }

    @Test
    public void testOneSessionAtTime() throws Exception {
        UUID uuid = myService.beginSession(null, null, BUILD, PluginChannel.nightly);

        expectThrows(PlatformDeployService.SessionConflictException.class, () -> myService.beginSession(null, null, BUILD + 1, PluginChannel.nightly));

        myService.abort(uuid);

        assertNotNull(myService.beginSession(null, null, BUILD + 1, PluginChannel.nightly));
    }

    @Test
    public void testRepeatedBeginReturnsSameSession() throws Exception {
        UUID uuid = myService.beginSession(null, null, BUILD, PluginChannel.nightly);

        assertEquals(uuid, myService.beginSession(null, null, BUILD, PluginChannel.nightly));

        upload(uuid, "consulo.dist.mac64.raw.tar.gz");
        myService.finishUpload(uuid);

        expectThrows(PlatformDeployService.SessionConflictException.class, () -> myService.beginSession(null, null, BUILD, PluginChannel.nightly));
    }

    @Test
    public void testWrongKinds() throws Exception {
        UUID uuid = myService.beginSession(null, null, BUILD, PluginChannel.nightly);

        expectThrows(IllegalArgumentException.class, () -> upload(uuid, "consulo.dist.mac64.tar.gz"));
        expectThrows(IllegalArgumentException.class, () -> upload(uuid, "consulo.dist.mac64.no.jre.tar.gz"));

        upload(uuid, "consulo.dist.linux64.tar.gz");
        expectThrows(PlatformDeployService.SessionConflictException.class, () -> upload(uuid, "consulo.dist.linux64.tar.gz"));

        upload(uuid, "consulo.dist.mac64.raw.tar.gz");
        myService.finishUpload(uuid);

        expectThrows(IllegalArgumentException.class, () -> signUpload(uuid, "consulo.dist.linux64.tar.gz"));
        expectThrows(IllegalArgumentException.class, () -> signUpload(uuid, "consulo.dist.macA64.tar.gz"));
        expectThrows(IllegalArgumentException.class, () -> myService.signDownload(uuid, "consulo.dist.linux64"));
        expectThrows(PlatformDeployService.SessionConflictException.class, () -> upload(uuid, "consulo.dist.linux.no.jre.tar.gz"));
        expectThrows(PlatformDeployService.SessionConflictException.class, () -> myService.close(uuid));

        Collection<?> leftovers;
        try (var stream = Files.list(sessionsDir().resolve(uuid.toString()))) {
            leftovers = stream.filter(it -> it.getFileName().toString().endsWith(".part")).toList();
        }
        assertTrue(leftovers.isEmpty());
    }

    @Test
    public void testSignFailed() throws Exception {
        UUID uuid = myService.beginSession(null, null, BUILD, PluginChannel.nightly);

        upload(uuid, "consulo.dist.mac64.raw.tar.gz");
        myService.finishUpload(uuid);

        myService.fail(uuid, "notarization rejected");

        assertEquals(PlatformDeploySessionState.FAILED, state(uuid).get("state"));
        assertEquals("notarization rejected", state(uuid).get("message"));
        expectThrows(PlatformDeployService.SessionConflictException.class, () -> myService.close(uuid));
        expectThrows(PlatformDeployService.SessionConflictException.class, () -> signUpload(uuid, "consulo.dist.mac64.tar.gz"));
    }

    @Test
    public void testSessionSurvivesRestart() throws Exception {
        UUID uuid = myService.beginSession(null, null, BUILD, PluginChannel.nightly);

        upload(uuid, "consulo.dist.mac64.raw.tar.gz");
        myService.finishUpload(uuid);

        myService = newService();

        assertEquals(PlatformDeploySessionState.SIGNING, state(uuid).get("state"));

        signUpload(uuid, "consulo.dist.mac64.tar.gz");
        signUpload(uuid, "consulo.dist.mac64.dmg.dmg");

        assertEquals(PlatformDeploySessionState.SIGNED, state(uuid).get("state"));

        myService.close(uuid);
        assertEquals(PlatformDeploySessionState.PUBLISHED, state(uuid).get("state"));
    }

    @Test
    public void testPublishRunsInBackgroundAndResumesAfterRestart() throws Exception {
        List<Runnable> tasks = new ArrayList<>();
        myService = newService(tasks::add);

        UUID uuid = myService.beginSession(null, null, BUILD, PluginChannel.nightly);
        upload(uuid, "consulo.dist.linux64.tar.gz");
        myService.finishUpload(uuid);

        myService.close(uuid);

        assertEquals(PlatformDeploySessionState.PUBLISHING, state(uuid).get("state"));
        assertEquals(1, tasks.size());
        assertNull(published("consulo.dist.linux64"));

        expectThrows(PlatformDeployService.SessionConflictException.class, () -> myService.abort(uuid));
        expectThrows(PlatformDeployService.SessionConflictException.class, () -> myService.fail(uuid, "x"));
        expectThrows(PlatformDeployService.SessionConflictException.class, () -> myService.beginSession(null, null, BUILD + 1, PluginChannel.nightly));

        myService = newService();

        assertEquals(PlatformDeploySessionState.PUBLISHED, state(uuid).get("state"));
        assertNotNull(published("consulo.dist.linux64"));
    }

    @Test
    public void testNoJreMacFallback() {
        assertEquals("consulo.dist.mac64", RepositoryUtil.mapFromOldPlatformId("consulo.dist.mac64.no.jre"));
        assertEquals("consulo.dist.macA64", RepositoryUtil.mapFromOldPlatformId("consulo.dist.macA64.no.jre"));
        assertEquals("consulo.dist.mac64", RepositoryUtil.mapFromOldPlatformId("consulo-mac-no-jre"));
    }

    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private static void expectThrows(Class<? extends Throwable> expected, ThrowingRunnable runnable) {
        try {
            runnable.run();
        }
        catch (Throwable e) {
            if (expected.isInstance(e)) {
                return;
            }
            throw new AssertionError("Expected " + expected.getName() + ", got " + e, e);
        }
        fail("Expected " + expected.getName());
    }

    private PlatformDeployService newService() throws IOException {
        return newService(Runnable::run);
    }

    private PluginNode published(String id) {
        return myChannelsService.getRepositoryByChannel(PluginChannel.nightly).select(String.valueOf(BUILD), id, null, true);
    }

    private PlatformDeployService newService(TaskExecutor taskExecutor) throws IOException {
        PlatformDeployService service = new PlatformDeployService(myObjectMapper, myPluginDeployService, myWorkDirectoryService, myGithubReleaseService, taskExecutor, "consulo/distro-signer", 5);
        service.loadSessions();
        return service;
    }

    private Map<String, Object> state(UUID uuid) {
        Map<String, Object> info = myService.getStateInfo(uuid);
        assertNotNull(info);
        return info;
    }

    private void upload(UUID uuid, String fileName) throws IOException {
        myService.upload(uuid, fileName, () -> new ByteArrayInputStream(fileName.getBytes(StandardCharsets.UTF_8)));
    }

    private void signUpload(UUID uuid, String fileName) throws IOException {
        myService.signUpload(uuid, fileName, () -> new ByteArrayInputStream(fileName.getBytes(StandardCharsets.UTF_8)));
    }

    private Path sessionsDir() {
        return myTempDir.resolve("platformDeploySessions");
    }
}
