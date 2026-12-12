package net.minecraft.client.renderer.chunk;

import io.sculk.overlay.client.mesh.SculkStableMeshTaskQueue;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection.CompileTask;
import net.minecraft.world.phys.Vec3;

/** Exact CompileTaskDynamicQueue adapter selected by adapter.json. */
public final class SculkCompileTaskDynamicQueue extends CompileTaskDynamicQueue {
    private static final MinecraftTaskAdapter TASK_ADAPTER = new MinecraftTaskAdapter();

    private final SculkStableMeshTaskQueue<CompileTask, Vec3> queue =
        new SculkStableMeshTaskQueue<>(TASK_ADAPTER);

    @Override
    public synchronized void add(final CompileTask task) {
        this.queue.add(task);
    }

    @Override
    public synchronized CompileTask poll(final Vec3 cameraPosition) {
        return this.queue.poll(cameraPosition);
    }

    @Override
    public synchronized int size() {
        return this.queue.size();
    }

    @Override
    public synchronized void clear() {
        this.queue.clear();
    }

    private static final class MinecraftTaskAdapter
        implements SculkStableMeshTaskQueue.TaskAdapter<CompileTask, Vec3> {
        @Override
        public boolean isCancelled(final CompileTask task) {
            return task.isCancelled.get();
        }

        @Override
        public boolean isRecompile(final CompileTask task) {
            return task.isRecompile();
        }

        @Override
        public double distanceSquared(final CompileTask task, final Vec3 cameraPosition) {
            return task.getRenderOrigin().distToCenterSqr(cameraPosition);
        }

        @Override
        public boolean sameCamera(final Vec3 first, final Vec3 second) {
            return Double.doubleToRawLongBits(first.x) == Double.doubleToRawLongBits(second.x)
                && Double.doubleToRawLongBits(first.y) == Double.doubleToRawLongBits(second.y)
                && Double.doubleToRawLongBits(first.z) == Double.doubleToRawLongBits(second.z);
        }

        @Override
        public void cancel(final CompileTask task) {
            task.cancel();
        }
    }
}
