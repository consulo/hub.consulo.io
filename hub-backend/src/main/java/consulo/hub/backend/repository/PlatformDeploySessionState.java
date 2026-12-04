package consulo.hub.backend.repository;

/**
 * @author VISTALL
 * @since 2026-12-03
 */
public enum PlatformDeploySessionState {
    UPLOADING,
    SIGNING,
    SIGNED,
    PUBLISHING,
    PUBLISHED,
    FAILED
}
