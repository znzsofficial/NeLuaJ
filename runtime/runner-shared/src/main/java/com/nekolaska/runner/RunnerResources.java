package com.nekolaska.runner;

import android.app.Activity;
import android.content.res.Resources;
import android.content.res.loader.ResourcesLoader;
import android.content.res.loader.ResourcesProvider;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import com.nekolaska.ui.PageController.NativeResources;
import java.io.IOException;

/** Compiled resource-only APKs never enter the application context or the installed Runtime. */
final class RunnerResources {
    private RunnerResources() {}

    static NativeResources open(byte[] apk) throws IOException {
        if (Build.VERSION.SDK_INT < 30)
            throw new IOException("内置运行加载 Android 资源需要 Android 11（API 30）或更高版本，请打包安装后运行");
        if (apk.length == 0) throw new IOException("工程 Android 资源包为空");
        try {
            return Api30.open(apk);
        } catch (ErrnoException | IOException | RuntimeException | LinkageError e) {
            throw new IOException("无法加载工程 Android 资源包：" + e.getMessage(), e);
        }
    }

    // Keep loader types and method references off the old platform's verification path.
    @android.annotation.TargetApi(30)
    private static final class Api30 implements NativeResources {
        private final ResourcesProvider provider;

        private Api30(ResourcesProvider provider) { this.provider = provider; }

        /** On the compiler queue. Both descriptors can close once loadFromApk takes a duplicate. */
        static Api30 open(byte[] apk) throws ErrnoException, IOException {
            var fd = Os.memfd_create("nelua-res", 0);
            ResourcesProvider provider = null;
            try {
                try {
                    int offset = 0;
                    while (offset < apk.length) {
                        int n = Os.pwrite(fd, apk, offset, apk.length - offset, offset);
                        if (n <= 0) throw new IOException("资源包写入未完成");
                        offset += n;
                    }
                    try (var file = ParcelFileDescriptor.dup(fd)) {
                        provider = ResourcesProvider.loadFromApk(file);
                    }
                } finally {
                    Os.close(fd);
                }
                return new Api30(provider);
            } catch (ErrnoException | IOException | RuntimeException | Error failure) {
                if (provider != null) provider.close();
                throw failure;
            }
        }

        @Override public Runnable attach(Activity activity) {
            Resources resources = activity.getResources();
            if (resources == activity.getApplication().getResources() || resources == Resources.getSystem())
                throw new IllegalStateException("无法隔离当前页面的 Android 资源");
            var loader = new ResourcesLoader();
            Runnable detach = () -> {
                try { resources.removeLoaders(loader); }
                finally { loader.clearProviders(); }
            };
            try {
                loader.addProvider(provider);
                resources.addLoaders(loader);
                return detach;
            } catch (RuntimeException | Error failure) {
                try { detach.run(); }
                catch (RuntimeException cleanup) { failure.addSuppressed(cleanup); }
                throw failure;
            }
        }

        @Override public void close() { provider.close(); }
    }
}
