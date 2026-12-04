package consulo.hub.backend.repository.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import consulo.hub.backend.impl.WorkDirectoryServiceImpl;
import consulo.hub.backend.repository.PlatformDeployService;
import consulo.hub.backend.repository.PlatformDeploySessionState;
import consulo.hub.backend.repository.PluginDeployService;
import consulo.hub.backend.repository.analyzer.PluginAnalyzerServiceImpl;
import consulo.hub.backend.repository.analyzer.builtin.BuiltinPluginAnalyzerRunnerFactory;
import consulo.hub.backend.repository.impl.store.neww.NewRepositoryChannelsService;
import consulo.hub.shared.auth.domain.UserAccount;
import consulo.hub.shared.repository.PluginChannel;
import consulo.hub.shared.repository.PluginNode;
import consulo.webservice.StubPluginHistoryServiceImpl;
import consulo.webservice.SyncTempFileServiceImpl;
import consulo.webservice.stub.StubGithubReleaseServiceImpl;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.FileSystemUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * @author VISTALL
 * @since 2026-12-03
 */
public class PlatformDeployRestControllerTest extends Assert {
    private static final int BUILD = 4701;

    private static final long WAIT_LIMIT = 10_000;

    private Path myTempDir;
    private PlatformDeployRestController myController;
    private NewRepositoryChannelsService myChannelsService;

    private UserAccount myJenkins;
    private UserAccount mySigner;
    private UserAccount myUser;

    @Before
    public void before() throws Exception {
        myTempDir = Files.createTempDirectory("platformDeployRestControllerTest");

        WorkDirectoryServiceImpl workDirectoryService = new WorkDirectoryServiceImpl(myTempDir.toAbsolutePath().toString());
        workDirectoryService.init();

        SyncTempFileServiceImpl tempFileService = new SyncTempFileServiceImpl(workDirectoryService);
        tempFileService.init();

        NewRepositoryChannelsService channelsService = new NewRepositoryChannelsService(workDirectoryService, tempFileService, Runnable::run);
        channelsService.init();
        myChannelsService = channelsService;

        ObjectMapper objectMapper = new ObjectMapper();
        StubGithubReleaseServiceImpl githubReleaseService = new StubGithubReleaseServiceImpl();

        PluginAnalyzerServiceImpl pluginAnalyzerService = new PluginAnalyzerServiceImpl(tempFileService, new BuiltinPluginAnalyzerRunnerFactory(objectMapper));

        PluginDeployService pluginDeployService = new PluginDeployService(tempFileService, pluginAnalyzerService, objectMapper, new StubPluginHistoryServiceImpl(), channelsService, githubReleaseService);

        PlatformDeployService platformDeployService = new PlatformDeployService(objectMapper, pluginDeployService, workDirectoryService, githubReleaseService, Runnable::run, "consulo/distro-signer", 5);
        platformDeployService.loadSessions();

        myController = new PlatformDeployRestController(objectMapper, platformDeployService);

        myJenkins = account(UserAccount.ROLE_SUPERDEPLOYER);
        mySigner = account(UserAccount.ROLE_SIGN_UPLOADER);
        myUser = account(0);
    }

    @After
    public void after() throws IOException {
        FileSystemUtils.deleteRecursively(myTempDir);
    }

    @Test
    public void testJenkinsWaitsForSignerAndCloses() throws Exception {
        UUID uuid = beginAndUpload();

        AtomicReference<Throwable> signerError = new AtomicReference<>();
        Thread signer = new Thread(() -> {
            try {
                Thread.sleep(300);

                for (String variant : List.of("mac64", "macA64")) {
                    ResponseEntity<?> response = myController.signDownload(uuid, "consulo.dist." + variant + ".raw", mySigner);
                    try (InputStream stream = ((Resource) response.getBody()).getInputStream()) {
                        assertEquals("consulo.dist." + variant + ".raw.tar.gz", new String(stream.readAllBytes(), StandardCharsets.UTF_8));
                    }

                    Thread.sleep(100);
                    myController.signUpload(uuid, file("consulo.dist." + variant + ".tar.gz"), mySigner);
                    myController.signUpload(uuid, file("consulo.dist." + variant + ".dmg.dmg"), mySigner);
                }
            }
            catch (Throwable e) {
                signerError.set(e);
            }
        });
        signer.start();

        String state = waitState(uuid, PlatformDeploySessionState.SIGNING);

        signer.join();
        assertNull(signerError.get());

        assertEquals(PlatformDeploySessionState.SIGNED.name(), state);

        myController.close(uuid, myJenkins);

        assertEquals(PlatformDeploySessionState.PUBLISHED.name(), waitState(uuid, PlatformDeploySessionState.PUBLISHING));

        for (String id : List.of("consulo.dist.linux64", "consulo.dist.mac64", "consulo.dist.mac64.dmg", "consulo.dist.macA64", "consulo.dist.macA64.dmg")) {
            PluginNode node = myChannelsService.getRepositoryByChannel(PluginChannel.nightly).select(String.valueOf(BUILD), id, null, true);
            assertNotNull(id, node);
        }
    }

    @Test
    public void testSignerFailureStopsWaiting() throws Exception {
        UUID uuid = beginAndUpload();

        Thread signer = new Thread(() -> {
            try {
                Thread.sleep(300);
                myController.signFailed(uuid, "notarization rejected", mySigner);
            }
            catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        signer.start();

        long start = System.currentTimeMillis();
        String state = waitState(uuid, PlatformDeploySessionState.SIGNING);
        signer.join();

        assertEquals(PlatformDeploySessionState.FAILED.name(), state);
        assertTrue(System.currentTimeMillis() - start < WAIT_LIMIT);
        assertEquals("notarization rejected", myController.signState(uuid, myJenkins).getBody().get("message"));

        expectThrows(PlatformDeployService.SessionConflictException.class, () -> myController.close(uuid, myJenkins));

        myController.abort(uuid, myJenkins);

        assertEquals(HttpStatus.NOT_FOUND, myController.signState(uuid, myJenkins).getStatusCode());
        assertNotNull(myController.begin(PluginChannel.nightly, null, null, BUILD + 1, myJenkins).get("uuid"));
    }

    @Test
    public void testRoles() throws Exception {
        expectThrows(NotAuthorizedException.class, () -> myController.begin(PluginChannel.nightly, null, null, BUILD, mySigner));
        expectThrows(NotAuthorizedException.class, () -> myController.begin(PluginChannel.nightly, null, null, BUILD, myUser));
        expectThrows(NotAuthorizedException.class, () -> myController.begin(PluginChannel.nightly, null, null, BUILD, null));

        UUID uuid = beginAndUpload();

        expectThrows(NotAuthorizedException.class, () -> myController.upload(uuid, file("consulo.dist.linux.no.jre.tar.gz"), mySigner));
        expectThrows(NotAuthorizedException.class, () -> myController.close(uuid, mySigner));
        expectThrows(NotAuthorizedException.class, () -> myController.abort(uuid, mySigner));
        expectThrows(NotAuthorizedException.class, () -> myController.signState(uuid, myUser));
        expectThrows(NotAuthorizedException.class, () -> myController.signDownload(uuid, "consulo.dist.mac64.raw", myUser));
        expectThrows(NotAuthorizedException.class, () -> myController.signDownload(uuid, "consulo.dist.mac64.raw", null));
        expectThrows(NotAuthorizedException.class, () -> myController.signUpload(uuid, file("consulo.dist.mac64.tar.gz"), myUser));
        expectThrows(NotAuthorizedException.class, () -> myController.signFailed(uuid, "x", myUser));

        assertEquals(HttpStatus.OK, myController.signState(uuid, mySigner).getStatusCode());
    }

    private UUID beginAndUpload() throws Exception {
        UUID uuid = UUID.fromString((String) myController.begin(PluginChannel.nightly, null, null, BUILD, myJenkins).get("uuid"));

        expectThrows(PlatformDeployService.SessionConflictException.class, () -> myController.begin(PluginChannel.nightly, null, null, BUILD + 1, myJenkins));

        myController.upload(uuid, file("consulo.dist.linux64.tar.gz"), myJenkins);
        myController.upload(uuid, file("consulo.dist.mac64.raw.tar.gz"), myJenkins);
        myController.upload(uuid, file("consulo.dist.macA64.raw.tar.gz"), myJenkins);

        Map<String, Object> state = myController.finishUpload(uuid, myJenkins);
        assertEquals(PlatformDeploySessionState.SIGNING, state.get("state"));
        assertEquals(Set.of("consulo.dist.mac64", "consulo.dist.mac64.dmg", "consulo.dist.macA64", "consulo.dist.macA64.dmg"), state.get("missingSignedIds"));
        return uuid;
    }

    private String waitState(UUID uuid, PlatformDeploySessionState waitingState) throws InterruptedException {
        long start = System.currentTimeMillis();
        while (true) {
            ResponseEntity<Map<String, Object>> response = myController.signState(uuid, myJenkins);
            assertEquals(HttpStatus.OK, response.getStatusCode());

            String state = String.valueOf(response.getBody().get("state"));
            if (!waitingState.name().equals(state)) {
                return state;
            }

            if (System.currentTimeMillis() - start > WAIT_LIMIT) {
                fail("Session is still signing after " + WAIT_LIMIT + " ms");
            }

            Thread.sleep(50);
        }
    }

    private static UserAccount account(int rights) {
        UserAccount account = new UserAccount();
        account.setUsername("user" + rights + "@consulo.io");
        account.setRights(rights);
        return account;
    }

    private static MultipartFile file(String fileName) {
        byte[] bytes = fileName.getBytes(StandardCharsets.UTF_8);
        return new MultipartFile() {
            @Override
            public String getName() {
                return "file";
            }

            @Override
            public String getOriginalFilename() {
                return fileName;
            }

            @Override
            public String getContentType() {
                return "application/octet-stream";
            }

            @Override
            public boolean isEmpty() {
                return false;
            }

            @Override
            public long getSize() {
                return bytes.length;
            }

            @Override
            public byte[] getBytes() {
                return bytes;
            }

            @Override
            public InputStream getInputStream() {
                return new ByteArrayInputStream(bytes);
            }

            @Override
            public void transferTo(File dest) throws IOException {
                Files.write(dest.toPath(), bytes);
            }
        };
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
}
