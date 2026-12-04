package consulo.hub.backend.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import consulo.hub.backend.WorkDirectoryService;
import consulo.hub.backend.github.release.GithubReleaseService;
import consulo.hub.shared.repository.PluginChannel;
import consulo.hub.shared.repository.util.PlatformNodeDeployKind;
import consulo.hub.shared.repository.util.PlatformNodeDesc;
import consulo.hub.shared.repository.util.RepositoryUtil;
import consulo.util.io.FileUtil;
import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.util.function.ThrowingSupplier;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;

/**
 * @author VISTALL
 * @since 2024-11-10
 */
@Service
public class PlatformDeployService {
    public static class SessionConflictException extends RuntimeException {
        public SessionConflictException(String message) {
            super(message);
        }
    }

    private static final Logger LOG = LoggerFactory.getLogger(PlatformDeployService.class);

    private static final String SESSION_FILE = "session.json";
    private static final String SIGN_REQUEST_FILE = "CONSULO-BUILD.txt";

    private final ObjectMapper myObjectMapper;
    private final PluginDeployService myPluginDeployService;
    private final WorkDirectoryService myWorkDirectoryService;
    private final GithubReleaseService myGithubReleaseService;
    private final TaskExecutor myTaskExecutor;
    private final String mySignRepository;
    private final Duration mySessionTimeToLive;

    private final ReentrantLock myLock = new ReentrantLock();

    private final Map<UUID, PlatformDeploySession> mySessions = new HashMap<>();

    @Autowired
    public PlatformDeployService(ObjectMapper objectMapper,
                                 PluginDeployService pluginDeployService,
                                 WorkDirectoryService workDirectoryService,
                                 GithubReleaseService githubReleaseService,
                                 TaskExecutor taskExecutor,
                                 @Value("${platform.sign.repository:consulo/distro-signer}") String signRepository,
                                 @Value("${platform.deploy.session.ttl.hours:5}") int sessionTimeToLiveHours) {
        myObjectMapper = objectMapper;
        myPluginDeployService = pluginDeployService;
        myWorkDirectoryService = workDirectoryService;
        myGithubReleaseService = githubReleaseService;
        myTaskExecutor = taskExecutor;
        mySignRepository = signRepository;
        mySessionTimeToLive = Duration.ofHours(sessionTimeToLiveHours);
    }

    @PostConstruct
    public void loadSessions() throws IOException {
        Path sessionsDir = getSessionsDir();
        if (!Files.isDirectory(sessionsDir)) {
            return;
        }

        try (Stream<Path> stream = Files.list(sessionsDir)) {
            for (Path dir : stream.toList()) {
                Path sessionFile = dir.resolve(SESSION_FILE);
                if (!Files.exists(sessionFile)) {
                    FileUtil.delete(dir.toFile());
                    continue;
                }

                try {
                    PlatformDeploySession session = myObjectMapper.readValue(sessionFile.toFile(), PlatformDeploySession.class);
                    mySessions.put(session.uuid, session);

                    if (session.state == PlatformDeploySessionState.PUBLISHING) {
                        myTaskExecutor.execute(() -> publish(session.uuid));
                    }
                }
                catch (Exception e) {
                    LOG.error("Failed to load platform deploy session " + dir, e);
                }
            }
        }
    }

    @Nonnull
    public UUID beginSession(@Nullable RestPluginGithubInfo githubInfo,
                             @Nullable RestPluginHistoryEntry[] historyEntries,
                             int platformVersion,
                             @Nonnull PluginChannel channel) throws IOException {
        myLock.lock();
        try {
            for (PlatformDeploySession other : List.copyOf(mySessions.values())) {
                if (other.state == PlatformDeploySessionState.PUBLISHED) {
                    remove(other.uuid);
                    continue;
                }

                if (other.platformVersion == platformVersion && other.state == PlatformDeploySessionState.UPLOADING) {
                    return other.uuid;
                }

                throw new SessionConflictException("Platform deploy session " + other.uuid + " for build " + other.platformVersion + " is still open");
            }

            PlatformDeploySession session = new PlatformDeploySession();
            session.uuid = UUID.randomUUID();
            session.platformVersion = platformVersion;
            session.channel = channel;
            session.githubInfo = githubInfo;
            session.historyEntries = historyEntries;
            session.startTime = System.currentTimeMillis();

            Files.createDirectories(getSessionDir(session.uuid));

            mySessions.put(session.uuid, session);

            save(session);

            return session.uuid;
        }
        finally {
            myLock.unlock();
        }
    }

    public void upload(@Nonnull UUID uuid, @Nonnull String fileName, @Nonnull ThrowingSupplier<InputStream> streamSupplier) throws IOException {
        acceptFile(uuid, fileName, streamSupplier, PlatformDeploySessionState.UPLOADING, Set.of(PlatformNodeDeployKind.PUBLIC, PlatformNodeDeployKind.RAW));
    }

    public void finishUpload(@Nonnull UUID uuid) throws IOException {
        PlatformDeploySession session;

        myLock.lock();
        try {
            session = getSession(uuid, PlatformDeploySessionState.UPLOADING);

            if (session.getRawIds().isEmpty()) {
                session.state = PlatformDeploySessionState.SIGNED;
                save(session);
                return;
            }

            session.state = PlatformDeploySessionState.SIGNING;
            save(session);
        }
        finally {
            myLock.unlock();
        }

        try {
            String content = session.platformVersion + " " + session.uuid + "\n";

            myGithubReleaseService.updateRepositoryFile(mySignRepository, SIGN_REQUEST_FILE, content, "Consulo Build #" + session.platformVersion);
        }
        catch (Exception e) {
            LOG.error("Failed to request signing for build " + session.platformVersion, e);

            fail(uuid, "Failed to request signing: " + e.getMessage());
        }
    }

    @Nonnull
    public Path signDownload(@Nonnull UUID uuid, @Nonnull String id) {
        myLock.lock();
        try {
            PlatformDeploySession session = getSession(uuid, PlatformDeploySessionState.SIGNING);

            PlatformNodeDesc node = PlatformNodeDesc.getNode(id);
            String fileName = session.files.get(id);
            if (node == null || node.deployKind() != PlatformNodeDeployKind.RAW || fileName == null) {
                throw new IllegalArgumentException("No file for signing: " + id);
            }

            return getSessionDir(uuid).resolve(fileName);
        }
        finally {
            myLock.unlock();
        }
    }

    public void signUpload(@Nonnull UUID uuid, @Nonnull String fileName, @Nonnull ThrowingSupplier<InputStream> streamSupplier) throws IOException {
        acceptFile(uuid, fileName, streamSupplier, PlatformDeploySessionState.SIGNING, Set.of(PlatformNodeDeployKind.SIGNED));
    }

    public void fail(@Nonnull UUID uuid, @Nullable String message) throws IOException {
        myLock.lock();
        try {
            PlatformDeploySession session = mySessions.get(uuid);
            if (session == null) {
                throw new IllegalArgumentException("There no session for: " + uuid);
            }

            if (session.state == PlatformDeploySessionState.SIGNED
                || session.state == PlatformDeploySessionState.PUBLISHING
                || session.state == PlatformDeploySessionState.PUBLISHED) {
                throw new SessionConflictException("Session " + uuid + " is already " + session.state);
            }

            session.state = PlatformDeploySessionState.FAILED;
            session.message = message;
            save(session);
        }
        finally {
            myLock.unlock();
        }
    }

    @Nullable
    public Map<String, Object> getStateInfo(@Nonnull UUID uuid) {
        myLock.lock();
        try {
            PlatformDeploySession session = mySessions.get(uuid);
            if (session == null) {
                return null;
            }

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("uuid", session.uuid.toString());
            result.put("platformVersion", session.platformVersion);
            result.put("state", session.state);
            result.put("rawIds", session.getRawIds());
            result.put("missingSignedIds", session.getMissingSignedIds());
            if (session.message != null) {
                result.put("message", session.message);
            }
            return result;
        }
        finally {
            myLock.unlock();
        }
    }

    public void close(@Nonnull UUID uuid) throws IOException {
        myLock.lock();
        try {
            PlatformDeploySession session = getSession(uuid, PlatformDeploySessionState.SIGNED);

            session.state = PlatformDeploySessionState.PUBLISHING;
            save(session);
        }
        finally {
            myLock.unlock();
        }

        myTaskExecutor.execute(() -> publish(uuid));
    }

    private void publish(UUID uuid) {
        try {
            while (true) {
                PlatformDeploySession session;
                String id = null;
                Path file = null;

                myLock.lock();
                try {
                    session = getSession(uuid, PlatformDeploySessionState.PUBLISHING);

                    for (Map.Entry<String, String> entry : session.files.entrySet()) {
                        PlatformNodeDesc node = PlatformNodeDesc.getNode(entry.getKey());
                        if (node != null && node.deployKind() != PlatformNodeDeployKind.RAW && !session.published.contains(entry.getKey())) {
                            id = entry.getKey();
                            file = getSessionDir(uuid).resolve(entry.getValue());
                            break;
                        }
                    }

                    if (id == null) {
                        session.state = PlatformDeploySessionState.PUBLISHED;
                        session.files.clear();
                        deleteFiles(uuid);
                        save(session);
                        return;
                    }
                }
                finally {
                    myLock.unlock();
                }

                myPluginDeployService.deployPlatform(session.channel, session.githubInfo, session.platformVersion, id, file, session.historyEntries);

                myLock.lock();
                try {
                    session.published.add(id);
                    save(session);
                }
                finally {
                    myLock.unlock();
                }
            }
        }
        catch (Exception e) {
            LOG.error("Failed to publish platform deploy session " + uuid, e);

            myLock.lock();
            try {
                PlatformDeploySession session = mySessions.get(uuid);
                if (session != null) {
                    session.state = PlatformDeploySessionState.FAILED;
                    session.message = "Publish failed: " + e.getMessage();
                    save(session);
                }
            }
            catch (IOException ex) {
                LOG.error("Failed to save platform deploy session " + uuid, ex);
            }
            finally {
                myLock.unlock();
            }
        }
    }

    public void abort(@Nonnull UUID uuid) {
        myLock.lock();
        try {
            PlatformDeploySession session = mySessions.get(uuid);
            if (session == null) {
                throw new IllegalArgumentException("There no session for: " + uuid);
            }

            if (session.state == PlatformDeploySessionState.PUBLISHING) {
                throw new SessionConflictException("Session " + uuid + " is publishing");
            }

            remove(uuid);
        }
        finally {
            myLock.unlock();
        }
    }

    @Scheduled(fixedDelay = 10 * 60 * 1000)
    public void dropExpiredSessions() {
        myLock.lock();
        try {
            long now = System.currentTimeMillis();
            for (PlatformDeploySession session : List.copyOf(mySessions.values())) {
                if (session.state != PlatformDeploySessionState.PUBLISHING && now - session.startTime > mySessionTimeToLive.toMillis()) {
                    LOG.warn("Dropping expired platform deploy session " + session.uuid + " for build " + session.platformVersion);

                    remove(session.uuid);
                }
            }
        }
        finally {
            myLock.unlock();
        }
    }

    private void acceptFile(UUID uuid,
                            String fileName,
                            ThrowingSupplier<InputStream> streamSupplier,
                            PlatformDeploySessionState expectedState,
                            Set<PlatformNodeDeployKind> allowedKinds) throws IOException {
        String id = RepositoryUtil.extractIdFromFileName(fileName);
        PlatformNodeDesc node = PlatformNodeDesc.getNode(id);
        if (node == null) {
            throw new IllegalArgumentException("Unknown ID: " + id);
        }

        if (!allowedKinds.contains(node.deployKind())) {
            throw new IllegalArgumentException("ID " + id + " can't be uploaded here");
        }

        String targetName = node.id() + "." + node.ext();

        Path tempFile;

        myLock.lock();
        try {
            PlatformDeploySession session = getSession(uuid, expectedState);
            checkCanAccept(session, node);

            tempFile = Files.createTempFile(getSessionDir(uuid), targetName, ".part");
        }
        finally {
            myLock.unlock();
        }

        try (InputStream inputStream = streamSupplier.getWithException()) {
            Files.copy(inputStream, tempFile, StandardCopyOption.REPLACE_EXISTING);
        }
        catch (Exception e) {
            Files.deleteIfExists(tempFile);
            throw new IOException("Failed to receive " + fileName, e);
        }

        myLock.lock();
        try {
            PlatformDeploySession session = getSession(uuid, expectedState);
            checkCanAccept(session, node);

            Files.move(tempFile, getSessionDir(uuid).resolve(targetName), StandardCopyOption.REPLACE_EXISTING);

            session.files.put(node.id(), targetName);

            if (session.state == PlatformDeploySessionState.SIGNING && session.getMissingSignedIds().isEmpty()) {
                session.state = PlatformDeploySessionState.SIGNED;
            }

            save(session);
        }
        catch (RuntimeException e) {
            Files.deleteIfExists(tempFile);
            throw e;
        }
        finally {
            myLock.unlock();
        }
    }

    private static void checkCanAccept(PlatformDeploySession session, PlatformNodeDesc node) {
        if (session.files.containsKey(node.id())) {
            throw new SessionConflictException("ID " + node.id() + " is already uploaded");
        }

        if (node.deployKind() == PlatformNodeDeployKind.SIGNED && !session.files.containsKey(node.rawId())) {
            throw new IllegalArgumentException("ID " + node.id() + " has no unsigned file " + node.rawId() + " in session");
        }
    }

    private PlatformDeploySession getSession(UUID uuid, PlatformDeploySessionState expectedState) {
        PlatformDeploySession session = mySessions.get(uuid);
        if (session == null) {
            throw new IllegalArgumentException("There no session for: " + uuid);
        }

        if (session.state != expectedState) {
            throw new SessionConflictException("Session " + uuid + " is " + session.state + ", expected " + expectedState);
        }

        return session;
    }

    private void remove(UUID uuid) {
        mySessions.remove(uuid);

        FileUtil.delete(getSessionDir(uuid).toFile());
    }

    private void deleteFiles(UUID uuid) throws IOException {
        try (Stream<Path> stream = Files.list(getSessionDir(uuid))) {
            for (Path file : stream.toList()) {
                if (!file.getFileName().toString().equals(SESSION_FILE)) {
                    FileUtil.delete(file.toFile());
                }
            }
        }
    }

    private void save(PlatformDeploySession session) throws IOException {
        Path sessionDir = getSessionDir(session.uuid);
        Path tempFile = sessionDir.resolve(SESSION_FILE + ".tmp");

        myObjectMapper.writeValue(tempFile.toFile(), session);

        Files.move(tempFile, sessionDir.resolve(SESSION_FILE), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    private Path getSessionsDir() {
        return myWorkDirectoryService.getWorkingDirectory().resolve("platformDeploySessions");
    }

    private Path getSessionDir(UUID uuid) {
        return getSessionsDir().resolve(uuid.toString());
    }
}
