package consulo.hub.backend.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import consulo.hub.backend.TempFileService;
import consulo.hub.shared.repository.PluginChannel;
import consulo.hub.shared.repository.util.PlatformNodeDesc;
import consulo.hub.shared.repository.util.RepositoryUtil;
import org.apache.commons.io.IOUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.lang.NonNull;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.util.function.ThrowingSupplier;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;

/**
 * @author VISTALL
 * @since 2024-11-10
 */
@Service
public class PlatformDeployService {
    private final ObjectMapper myObjectMapper;
    private final PluginDeployService myPluginDeployService;
    private final TempFileService myTempFileService;

    private final ReentrantLock myLock = new ReentrantLock();

    private final Map<UUID, PlatformDeploySession> mySessions = new HashMap<>();

    @Autowired
    public PlatformDeployService(ObjectMapper objectMapper,
                                 PluginDeployService pluginDeployService,
                                 TempFileService tempFileService) {
        myObjectMapper = objectMapper;
        myPluginDeployService = pluginDeployService;
        myTempFileService = tempFileService;
    }

    @NonNull
    public UUID beginSession(@Nullable RestPluginGithubInfo pluginGithubInfo,
                             RestPluginHistoryEntry[] historyEntries,
                             int platformVersion,
                             PluginChannel channel) throws Exception {
        try {
            myLock.lock();

            UUID sessionId = UUID.randomUUID();

            PlatformDeploySession session = new PlatformDeploySession(sessionId, pluginGithubInfo, historyEntries, platformVersion, channel);

            // make sure about session override
            if (mySessions.put(sessionId, session) != null) {
                throw new IllegalArgumentException("Duplicate session start " + sessionId);
            }

            Path tempDir = myTempFileService.createTempFilePath("platformDeploy_" + platformVersion, sessionId.toString());
            session.setDir(tempDir);

            return sessionId;
        }
        finally {
            myLock.unlock();
        }
    }

    public void upload(UUID uuid, String fileName, ThrowingSupplier<InputStream> streamSupplier) throws Exception {
        try {
            myLock.lock();
            
            PlatformDeploySession session = mySessions.get(uuid);
            if (session == null) {
                throw new IllegalArgumentException("There no session for: " + uuid);
            }

            // cut extension, can be zip/tar.gz/exe
            String nodeIdStr = RepositoryUtil.extractIdFromFileName(fileName);
            PlatformNodeDesc nodeDesc = PlatformNodeDesc.getNode(nodeIdStr);

            if (nodeDesc == null) {
                throw new IllegalArgumentException("Unknown ID: " + nodeIdStr);
            }

            Path dir = session.getDir();

            Path platformFile = dir.resolve(fileName);

            try (OutputStream outputStream = Files.newOutputStream(platformFile)) {
                IOUtils.copy(streamSupplier.getWithException(), outputStream);
            }

            session.platformUploaded(nodeDesc, platformFile);
        }
        finally {
            myLock.unlock();
        }
    }
}
