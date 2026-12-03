package consulo.hub.backend.repository.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import consulo.hub.backend.repository.PlatformDeployService;
import consulo.hub.backend.repository.RestPluginGithubInfo;
import consulo.hub.backend.repository.RestPluginHistoryEntry;
import consulo.hub.shared.auth.Roles;
import consulo.hub.shared.auth.domain.UserAccount;
import consulo.hub.shared.repository.PluginChannel;
import consulo.hub.shared.repository.PluginNode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.nio.file.Path;
import java.util.List;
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
    public Map<String, Object> begin(@RequestParam("channel") PluginChannel channel,
                                     @RequestParam(value = "history", required = false) MultipartFile history,
                                     @RequestParam(value = "github", required = false) MultipartFile github,
                                     @RequestParam("platformVersion") int platformVersion,
                                     @AuthenticationPrincipal UserAccount userAccount) throws Exception {
        checkRole(userAccount, Roles.ROLE_SUPERDEPLOYER);

        RestPluginGithubInfo pluginGithubInfo = null;
        if (github != null) {
            pluginGithubInfo = myObjectMapper.readValue(github.getBytes(), RestPluginGithubInfo.class);
        }

        RestPluginHistoryEntry[] historyEntries = RestPluginHistoryEntry.processPluginHistory(myObjectMapper, () -> history == null ? null : history.getInputStream());

        UUID uuid = myPlatformDeployService.beginSession(pluginGithubInfo, historyEntries, platformVersion, channel);

        return Map.of("uuid", uuid.toString());
    }

    @RequestMapping(value = "/api/repository/platform/deploy/session/upload", method = RequestMethod.POST)
    public Map<String, Object> upload(@RequestParam("uuid") UUID uuid,
                                      @RequestParam("file") MultipartFile file,
                                      @AuthenticationPrincipal UserAccount userAccount) throws Exception {
        checkRole(userAccount, Roles.ROLE_SUPERDEPLOYER);

        myPlatformDeployService.upload(uuid, file.getOriginalFilename(), file::getInputStream);

        return Map.of("uuid", uuid.toString());
    }

    @RequestMapping(value = "/api/repository/platform/deploy/session/finishUpload", method = RequestMethod.POST)
    public Map<String, Object> finishUpload(@RequestParam("uuid") UUID uuid,
                                            @AuthenticationPrincipal UserAccount userAccount) throws Exception {
        checkRole(userAccount, Roles.ROLE_SUPERDEPLOYER);

        myPlatformDeployService.finishUpload(uuid);

        return state(uuid);
    }

    @RequestMapping(value = "/api/repository/platform/deploy/session/signState", method = RequestMethod.GET)
    public ResponseEntity<Map<String, Object>> signState(@RequestParam("uuid") UUID uuid,
                                                         @AuthenticationPrincipal UserAccount userAccount) {
        checkRole(userAccount, Roles.ROLE_SUPERDEPLOYER, Roles.ROLE_SIGN_UPLOADER);

        Map<String, Object> info = myPlatformDeployService.getStateInfo(uuid);
        if (info == null) {
            return ResponseEntity.notFound().build();
        }

        return ResponseEntity.ok(info);
    }

    @RequestMapping(value = "/api/repository/platform/deploy/session/signDownload", method = RequestMethod.GET)
    public ResponseEntity<?> signDownload(@RequestParam("uuid") UUID uuid,
                                          @RequestParam("id") String id,
                                          @AuthenticationPrincipal UserAccount userAccount) {
        checkRole(userAccount, Roles.ROLE_SUPERDEPLOYER, Roles.ROLE_SIGN_UPLOADER);

        Path file = myPlatformDeployService.signDownload(uuid, id);

        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + file.getFileName() + "\"")
            .body(new FileSystemResource(file));
    }

    @RequestMapping(value = "/api/repository/platform/deploy/session/signUpload", method = RequestMethod.POST)
    public Map<String, Object> signUpload(@RequestParam("uuid") UUID uuid,
                                          @RequestParam("file") MultipartFile file,
                                          @AuthenticationPrincipal UserAccount userAccount) throws Exception {
        checkRole(userAccount, Roles.ROLE_SIGN_UPLOADER, Roles.ROLE_SUPERDEPLOYER);

        myPlatformDeployService.signUpload(uuid, file.getOriginalFilename(), file::getInputStream);

        return state(uuid);
    }

    @RequestMapping(value = "/api/repository/platform/deploy/session/signFailed", method = RequestMethod.POST)
    public Map<String, Object> signFailed(@RequestParam("uuid") UUID uuid,
                                          @RequestParam(value = "message", required = false) String message,
                                          @AuthenticationPrincipal UserAccount userAccount) throws Exception {
        checkRole(userAccount, Roles.ROLE_SIGN_UPLOADER, Roles.ROLE_SUPERDEPLOYER);

        myPlatformDeployService.fail(uuid, message);

        return state(uuid);
    }

    @RequestMapping(value = "/api/repository/platform/deploy/session/close", method = RequestMethod.POST)
    public List<PluginNode> close(@RequestParam("uuid") UUID uuid,
                                  @AuthenticationPrincipal UserAccount userAccount) throws Exception {
        checkRole(userAccount, Roles.ROLE_SUPERDEPLOYER);

        return myPlatformDeployService.close(uuid);
    }

    @RequestMapping(value = "/api/repository/platform/deploy/session/abort", method = RequestMethod.POST)
    public Map<String, Object> abort(@RequestParam("uuid") UUID uuid,
                                     @AuthenticationPrincipal UserAccount userAccount) {
        checkRole(userAccount, Roles.ROLE_SUPERDEPLOYER);

        myPlatformDeployService.abort(uuid);

        return Map.of("uuid", uuid.toString());
    }

    @ExceptionHandler(PlatformDeployService.SessionConflictException.class)
    public ResponseEntity<Map<String, Object>> onConflict(PlatformDeployService.SessionConflictException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("message", e.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> onBadRequest(IllegalArgumentException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("message", e.getMessage()));
    }

    private Map<String, Object> state(UUID uuid) {
        Map<String, Object> info = myPlatformDeployService.getStateInfo(uuid);
        if (info == null) {
            throw new IllegalArgumentException("There no session for: " + uuid);
        }
        return info;
    }

    private static void checkRole(UserAccount userAccount, String... roles) {
        if (userAccount != null) {
            for (String role : roles) {
                if (userAccount.getAuthorities().contains(new SimpleGrantedAuthority(role))) {
                    return;
                }
            }
        }

        throw new NotAuthorizedException();
    }
}
