package consulo.hub.backend.repository;

import consulo.hub.shared.repository.PluginChannel;
import consulo.hub.shared.repository.util.PlatformNodeDesc;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * @author VISTALL
 * @since 2024-11-09
 */
public class PlatformDeploySession {
    private final UUID myUUID;
    private final RestPluginGithubInfo myPluginGithubInfo;
    private final RestPluginHistoryEntry[] myHistoryEntries;
    private final int myPlatformVersion;
    private final PluginChannel myChannel;
    private Path myDir;

    private final LocalDateTime myStartTime;

    private Map<PlatformNodeDesc, Path> myPlatformFiles = new ConcurrentHashMap<>();

    public PlatformDeploySession(UUID uuid,
                                 RestPluginGithubInfo pluginGithubInfo,
                                 RestPluginHistoryEntry[] historyEntries,
                                 int platformVersion,
                                 PluginChannel channel) {
        myUUID = uuid;
        myPluginGithubInfo = pluginGithubInfo;
        myHistoryEntries = historyEntries;
        myPlatformVersion = platformVersion;
        myChannel = channel;

        myStartTime = LocalDateTime.now();
    }

    public void platformUploaded(PlatformNodeDesc nodeDesc, Path path) {
        myPlatformFiles.put(nodeDesc, path);
    }

    public void setDir(Path dir) {
        myDir = dir;
    }

    public Path getDir() {
        return myDir;
    }
}
