package consulo.hub.pluginAnalyzer;

import consulo.annotation.access.RequiredReadAction;
import consulo.annotation.access.RequiredWriteAction;
import consulo.annotation.component.ComponentScope;
import consulo.application.Application;
import consulo.application.event.ApplicationListener;
import consulo.component.ComponentManager;
import consulo.component.bind.InjectingBinding;
import consulo.component.impl.internal.BaseComponentManager;
import consulo.component.internal.ComponentBinding;
import consulo.component.internal.inject.InjectingContainer;
import consulo.component.internal.inject.InjectingContainerBuilder;
import consulo.disposer.Disposable;
import consulo.project.ProjectManager;
import consulo.ui.ModalityState;
import consulo.ui.UIAccess;
import consulo.ui.annotation.RequiredUIAccess;
import consulo.ui.image.Image;
import consulo.util.collection.MultiMap;
import consulo.util.concurrent.coroutine.Continuation;
import consulo.util.lang.function.ThrowingSupplier;
import consulo.util.lang.ref.SimpleReference;
import consulo.virtualFileSystem.VirtualFileManager;
import consulo.virtualFileSystem.fileType.FileNameMatcherFactory;
import jakarta.annotation.Nonnull;
import org.jspecify.annotations.Nullable;

import java.awt.*;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * @author VISTALL
 * @since 2023-05-06
 */
public class AnalyzerApplication extends BaseComponentManager implements Application {
    private final ComponentBinding myComponentBinding;
    private final Disposable myLastDisposable;

    public AnalyzerApplication(Disposable lastDisposable, ComponentBinding componentBinding) {
        super(null, "AnalyzerApplication", ComponentScope.APPLICATION, componentBinding, false);
        myLastDisposable = lastDisposable;
        myComponentBinding = componentBinding;

        buildInjectingContainer();
    }

    @Override
    public ComponentManager getApplication() {
        return this;
    }

    @Override
    protected void fillListenerDescriptors(MultiMap<String, InjectingBinding> mapByTopic) {
    }

    @Nonnull
    @Override
    protected InjectingContainer findRootContainer() {
        return InjectingContainer.root(getClass().getClassLoader());
    }

    @Override
    protected void bootstrapInjectingContainer(@Nonnull InjectingContainerBuilder builder) {
        super.bootstrapInjectingContainer(builder);

        builder.bind(Application.class).to(this);
        // this fix for ArchiveFileType which require ArchiveFileType VirtualFileManager inside contructor
        builder.bind(VirtualFileManager.class).to(new StubVirtualFileManager());
        builder.bind(FileNameMatcherFactory.class).to(new FileNameMatcherFactoryImpl());
        builder.bind(ProjectManager.class).to(new StubProjectManager(this, myComponentBinding));
    }

    @Override
    public void runReadAction(@Nonnull Runnable action) {
        action.run();
    }

    @Override
    public <T> T runReadAction(@Nonnull Supplier<T> computation) {
        return computation.get();
    }

    @Override
    public boolean tryRunReadAction(@Nonnull Runnable action) {
        action.run();
        return true;
    }

    @Override
    public <T, E extends Throwable> boolean tryRunReadAction(SimpleReference<T> simpleReference, ThrowingSupplier<T, E> throwableSupplier)
        throws E {
        throw new UnsupportedOperationException();
    }

    @Override
    @RequiredUIAccess
    public void runWriteAction(@Nonnull Runnable action) {
        throw new UnsupportedOperationException();
    }

    @Override
    @RequiredUIAccess
    public <T> T runWriteAction(@Nonnull Supplier<T> computation) {
        throw new UnsupportedOperationException();
    }

    @Override
    @RequiredReadAction
    public void assertReadAccessAllowed() {
    }

    @Override
    @RequiredWriteAction
    public void assertWriteAccessAllowed() {
    }

    @Override
    @RequiredUIAccess
    public void assertIsDispatchThread() {
    }

    @Override
    public void addApplicationListener(@Nonnull ApplicationListener listener) {

    }

    @Override
    public void addApplicationListener(@Nonnull ApplicationListener listener, @Nonnull Disposable parent) {
    }

    @Override
    public void removeApplicationListener(@Nonnull ApplicationListener listener) {
    }

    @Override
    @RequiredUIAccess
    public @Nullable Continuation<Void> saveAll() {
        return null;
    }

    @Override
    public CompletableFuture<Void> saveAllWithProgress(UIAccess uiAccess) {
        return null;
    }

    @Override
    public void saveSettings() {
    }

    @Override
    public void exit() {
    }

    @Override
    public boolean isReadAccessAllowed() {
        return true;
    }

    @Override
    public boolean isDispatchThread() {
        throw new UnsupportedOperationException();
    }

    @Override
    public void invokeLater(@Nonnull Runnable runnable) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void invokeLater(@Nonnull Runnable runnable, @Nonnull BooleanSupplier expired) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void invokeLater(@Nonnull Runnable runnable, @Nonnull consulo.ui.ModalityState state) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void invokeLater(@Nonnull Runnable runnable, @Nonnull consulo.ui.ModalityState state, @Nonnull BooleanSupplier expired) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void invokeAndWait(@Nonnull Runnable runnable, @Nonnull consulo.ui.ModalityState modalityState) {
        throw new UnsupportedOperationException();
    }

    @Nonnull
    @Override
    public ModalityState getCurrentModalityState() {
        throw new UnsupportedOperationException();
    }

    @Nonnull
    @Override
    public ModalityState getModalityStateForComponent(@Nonnull Component c) {
        return getNoneModalityState();
    }

    @Nonnull
    @Override
    public ModalityState getDefaultModalityState() {
        return getNoneModalityState();
    }

    @Nonnull
    @Override
    public ModalityState getNoneModalityState() {
        return ModalityState.nonModal();
    }

    @Nonnull
    @Override
    public ModalityState getAnyModalityState() {
        throw new UnsupportedOperationException();
    }

    @Override
    public long getStartTime() {
        return 0;
    }

    @Override
    @RequiredUIAccess
    public long getIdleTime() {
        return 0;
    }

    @Override
    public boolean isHeadlessEnvironment() {
        return true;
    }

    @Nonnull
    @Override
    public Future<?> executeOnPooledThread(@Nonnull Runnable action) {
        throw new UnsupportedOperationException();
    }

    @Nonnull
    @Override
    public <T> Future<T> executeOnPooledThread(@Nonnull Callable<T> action) {
        throw new UnsupportedOperationException();
    }

    @Override
    public boolean isDisposeInProgress() {
        return false;
    }

    @Override
    public boolean isRestartCapable() {
        return false;
    }

    @Override
    public boolean isActive() {
        return true;
    }

    @Nonnull
    @Override
    public Image getIcon() {
        throw new UnsupportedOperationException();
    }

    @Nonnull
    @Override
    public UIAccess getLastUIAccess() {
        throw new UnsupportedOperationException();
    }

    @Override
    @RequiredUIAccess
    public <T, E extends Throwable> T runWriteAction(@Nonnull ThrowingSupplier<T, E> computation) throws E {
        throw new UnsupportedOperationException();
    }

    @Override
    public boolean hasWriteAction(@Nonnull Class<?> actionClass) {
        return false;
    }

    @Override
    public <T, E extends Throwable> T runReadAction(@Nonnull ThrowingSupplier<T, E> computation) throws E {
        return computation.getWithException();
    }
}
