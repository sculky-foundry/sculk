package io.sculk.patcher.launcher;

@FunctionalInterface
interface LauncherProcessGuard {
    void requireLauncherClosed();
}
