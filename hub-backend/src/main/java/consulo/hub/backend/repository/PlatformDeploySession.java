package consulo.hub.backend.repository;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import consulo.hub.shared.repository.PluginChannel;
import consulo.hub.shared.repository.util.PlatformNodeDeployKind;
import consulo.hub.shared.repository.util.PlatformNodeDesc;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * @author VISTALL
 * @since 2024-11-09
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class PlatformDeploySession {
    public UUID uuid;
    public int platformVersion;
    public PluginChannel channel;
    public RestPluginGithubInfo githubInfo;
    public RestPluginHistoryEntry[] historyEntries;
    public long startTime;

    public PlatformDeploySessionState state = PlatformDeploySessionState.UPLOADING;
    public String message;

    public Map<String, String> files = new LinkedHashMap<>();
    public Set<String> published = new LinkedHashSet<>();

    @JsonIgnore
    public Set<String> getRawIds() {
        Set<String> result = new LinkedHashSet<>();
        for (String id : files.keySet()) {
            PlatformNodeDesc node = PlatformNodeDesc.getNode(id);
            if (node != null && node.deployKind() == PlatformNodeDeployKind.RAW) {
                result.add(id);
            }
        }
        return result;
    }

    @JsonIgnore
    public Set<String> getRequiredSignedIds() {
        Set<String> rawIds = getRawIds();
        Set<String> result = new LinkedHashSet<>();
        for (PlatformNodeDesc node : PlatformNodeDesc.values()) {
            if (node.deployKind() == PlatformNodeDeployKind.SIGNED && rawIds.contains(node.rawId())) {
                result.add(node.id());
            }
        }
        return result;
    }

    @JsonIgnore
    public Set<String> getMissingSignedIds() {
        Set<String> result = getRequiredSignedIds();
        result.removeAll(files.keySet());
        return result;
    }
}
