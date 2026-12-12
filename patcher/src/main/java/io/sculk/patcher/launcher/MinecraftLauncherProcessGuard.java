package io.sculk.patcher.launcher;

import io.sculk.patcher.PatcherException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;

final class MinecraftLauncherProcessGuard implements LauncherProcessGuard {
    private static final Set<String> LAUNCHER_EXECUTABLES = Set.of(
        "minecraft.exe",
        "minecraftlauncher.exe",
        "minecraft launcher.exe"
    );

    @Override
    public void requireLauncherClosed() {
        try (Stream<ProcessHandle> processes = ProcessHandle.allProcesses()) {
            boolean running = processes
                .filter(process -> process.pid() != ProcessHandle.current().pid())
                .map(ProcessHandle::info)
                .map(ProcessHandle.Info::command)
                .flatMap(java.util.Optional::stream)
                .map(Path::of)
                .map(Path::getFileName)
                .map(Path::toString)
                .map(name -> name.toLowerCase(Locale.ROOT))
                .anyMatch(LAUNCHER_EXECUTABLES::contains);
            if (running) {
                throw new PatcherException(
                    "Close Minecraft Launcher before installing or repairing a Sculk profile"
                );
            }
        } catch (PatcherException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw new PatcherException(
                "Unable to verify that Minecraft Launcher is closed",
                exception
            );
        }
    }
}
