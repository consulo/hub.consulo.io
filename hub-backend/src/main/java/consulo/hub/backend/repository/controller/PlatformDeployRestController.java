package consulo.hub.backend.repository.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import consulo.hub.backend.repository.PlatformDeployService;
import consulo.hub.backend.repository.RestPluginGithubInfo;
import consulo.hub.backend.repository.RestPluginHistoryEntry;
import consulo.hub.shared.auth.Roles;
import consulo.hub.shared.auth.domain.UserAccount;
import consulo.hub.shared.repository.PluginChannel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.Map;
import java.util.UUID;

/**
 * @author VISTALL
 * @since 2024-11-09
 */
@RestController
public class PlatformDeployRestController {
    private final ObjectMapper myObjectMapper;
    private final PlatformDeployService myPlatformDeployService;

    @Autowired
    public PlatformDeployRestController(ObjectMapper objectMapper, PlatformDeployService platformDeployService) {
        myObjectMapper = objectMapper;
        myPlatformDeployService = platformDeployService;
    }

    @RequestMapping(value = "/api/repository/platform/deploy/session/begin", method = RequestMethod.POST)
    public Map<String, Object> platformDeploySessionBegin(@RequestParam("channel") PluginChannel channel,
                                                          @RequestParam(value = "history", required = false) MultipartFile history,
                                                          @RequestParam(value = "github", required = false) MultipartFile github,
                                                          @RequestParam("platformVersion") int platformVersion,
                                                          @AuthenticationPrincipal UserAccount userAccount) throws Exception {
        if (!hasRole(userAccount, Roles.ROLE_SUPERDEPLOYER)) {
            throw new NotAuthorizedException();
        }

        RestPluginGithubInfo pluginGithubInfo = null;
        if (github != null) {
            pluginGithubInfo = myObjectMapper.readValue(github.getBytes(), RestPluginGithubInfo.class);
        }

        RestPluginHistoryEntry[] historyEntries = RestPluginHistoryEntry.processPluginHistory(myObjectMapper, () -> history == null ? null : history.getInputStream());

        UUID sessionId = myPlatformDeployService.beginSession(pluginGithubInfo, historyEntries, platformVersion, channel);

        return Map.of("uuid", sessionId);
    }

    @RequestMapping(value = "/api/repository/platform/deploy/session/upload", method = RequestMethod.POST)
    public Map<String, Object> platformDeploySessionUpload(@RequestParam("file") MultipartFile file,
                                                           @RequestParam("uuid") UUID uuid,
                                                           @AuthenticationPrincipal UserAccount userAccount) throws Exception {
        if (!hasRole(userAccount, Roles.ROLE_SUPERDEPLOYER)) {
            throw new NotAuthorizedException();
        }

        myPlatformDeployService.upload(uuid, file.getOriginalFilename(), file::getInputStream);

        return Map.of("uuid", uuid.toString());
    }

    private static boolean hasRole(UserAccount userAccount, String role) {
        return userAccount.getAuthorities().contains(new SimpleGrantedAuthority(role));
    }
}
