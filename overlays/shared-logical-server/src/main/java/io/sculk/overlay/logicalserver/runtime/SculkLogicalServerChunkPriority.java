package io.sculk.overlay.logicalserver.runtime;

import java.util.Objects;

public final class SculkLogicalServerChunkPriority {
    private SculkLogicalServerChunkPriority() {
    }

    public static long[] selectNearest(
        final long[] packedChunkPositions,
        final int centerX,
        final int centerZ,
        final int requestedLimit,
        final SculkLogicalServerParallelRuntime runtime
    ) {
        int[] indices = selectNearestIndices(
            packedChunkPositions,
            centerX,
            centerZ,
            requestedLimit,
            runtime
        );
        long[] selected = new long[indices.length];
        for (int index = 0; index < indices.length; index++) {
            selected[index] = packedChunkPositions[indices[index]];
        }
        return selected;
    }

    static int[] selectNearestIndices(
        final long[] packedChunkPositions,
        final int centerX,
        final int centerZ,
        final int requestedLimit,
        final SculkLogicalServerParallelRuntime runtime
    ) {
        Objects.requireNonNull(packedChunkPositions, "packedChunkPositions");
        Objects.requireNonNull(runtime, "runtime");
        long started = System.nanoTime();
        int limit = Math.max(0, Math.min(requestedLimit, packedChunkPositions.length));
        if (limit == 0) {
            runtime.recordChunkPrioritySelection(packedChunkPositions.length, 0, System.nanoTime() - started);
            return new int[0];
        }

        int[] result = selectPartitionIndices(
            packedChunkPositions,
            0,
            packedChunkPositions.length,
            centerX,
            centerZ,
            limit
        );
        runtime.recordChunkPrioritySelection(
            packedChunkPositions.length,
            result.length,
            System.nanoTime() - started
        );
        return result;
    }

    static long[] selectNearestSerial(
        final long[] packedChunkPositions,
        final int centerX,
        final int centerZ,
        final int requestedLimit
    ) {
        int[] indices = selectNearestSerialIndices(
            packedChunkPositions,
            centerX,
            centerZ,
            requestedLimit
        );
        long[] selected = new long[indices.length];
        for (int index = 0; index < indices.length; index++) {
            selected[index] = packedChunkPositions[indices[index]];
        }
        return selected;
    }

    static int[] selectNearestSerialIndices(
        final long[] packedChunkPositions,
        final int centerX,
        final int centerZ,
        final int requestedLimit
    ) {
        int limit = Math.max(0, Math.min(requestedLimit, packedChunkPositions.length));
        return limit == 0
            ? new int[0]
            : selectPartitionIndices(
                packedChunkPositions,
                0,
                packedChunkPositions.length,
                centerX,
                centerZ,
                limit
            );
    }

    private static int[] selectPartitionIndices(
        final long[] positions,
        final int from,
        final int to,
        final int centerX,
        final int centerZ,
        final int limit
    ) {
        int length = to - from;
        int selected = Math.min(limit, length);
        int[] selectedIndices = new int[selected];
        int[] selectedDistances = new int[selected];
        for (int index = 0; index < selected; index++) {
            int sourceIndex = from + index;
            selectedIndices[index] = sourceIndex;
            selectedDistances[index] = distanceSquared(positions[sourceIndex], centerX, centerZ);
        }

        if (selected == length) {
            stableSort(selectedIndices, selectedDistances);
            return selectedIndices;
        }

        for (int index = selected / 2 - 1; index >= 0; index--) {
            siftWorstDown(selectedIndices, selectedDistances, index, selected);
        }
        for (int index = from + selected; index < to; index++) {
            if ((index & 1023) == 0 && SculkLogicalServerParallelRuntime.cancellationRequested()) {
                throw new java.util.concurrent.CancellationException("Chunk-priority preparation cancelled");
            }
            int distance = distanceSquared(positions[index], centerX, centerZ);
            if (compare(distance, index, selectedDistances[0], selectedIndices[0]) < 0) {
                selectedIndices[0] = index;
                selectedDistances[0] = distance;
                siftWorstDown(selectedIndices, selectedDistances, 0, selected);
            }
        }
        stableSort(selectedIndices, selectedDistances);
        return selectedIndices;
    }

    private static void siftWorstDown(
        final int[] indices,
        final int[] distances,
        int parent,
        final int size
    ) {
        while (true) {
            int left = parent * 2 + 1;
            if (left >= size) {
                return;
            }
            int right = left + 1;
            int worst = right < size && compare(
                distances[right], indices[right], distances[left], indices[left]
            ) > 0 ? right : left;
            if (compare(distances[parent], indices[parent], distances[worst], indices[worst]) >= 0) {
                return;
            }
            swap(indices, distances, parent, worst);
            parent = worst;
        }
    }

    private static void stableSort(final int[] indices, final int[] distances) {
        if (indices.length < 2) {
            return;
        }
        int[] scratchIndices = new int[indices.length];
        int[] scratchDistances = new int[indices.length];
        for (int width = 1; width < indices.length;) {
            if (SculkLogicalServerParallelRuntime.cancellationRequested()) {
                throw new java.util.concurrent.CancellationException("Chunk-priority preparation cancelled");
            }
            int runWidth = width >= indices.length - width ? indices.length : width * 2;
            for (int from = 0; from < indices.length; from += runWidth) {
                int middle = Math.min(from + width, indices.length);
                int to = Math.min(from + runWidth, indices.length);
                mergeRange(indices, distances, scratchIndices, scratchDistances, from, middle, to);
            }
            System.arraycopy(scratchIndices, 0, indices, 0, indices.length);
            System.arraycopy(scratchDistances, 0, distances, 0, distances.length);
            if (runWidth == indices.length) {
                break;
            }
            width = runWidth;
        }
    }

    private static void mergeRange(
        final int[] indices,
        final int[] distances,
        final int[] scratchIndices,
        final int[] scratchDistances,
        final int from,
        final int middle,
        final int to
    ) {
        int left = from;
        int right = middle;
        for (int output = from; output < to; output++) {
            boolean takeLeft = right >= to || left < middle && compare(
                distances[left],
                indices[left],
                distances[right],
                indices[right]
            ) <= 0;
            int source = takeLeft ? left++ : right++;
            scratchIndices[output] = indices[source];
            scratchDistances[output] = distances[source];
        }
    }

    private static int distanceSquared(final long packed, final int centerX, final int centerZ) {
        int deltaX = (int) packed - centerX;
        int deltaZ = (int) (packed >>> 32) - centerZ;
        return deltaX * deltaX + deltaZ * deltaZ;
    }

    private static int compare(
        final int leftDistance,
        final int leftIndex,
        final int rightDistance,
        final int rightIndex
    ) {
        int distanceOrder = Integer.compare(leftDistance, rightDistance);
        return distanceOrder != 0 ? distanceOrder : Integer.compare(leftIndex, rightIndex);
    }

    private static void swap(
        final int[] indices,
        final int[] distances,
        final int left,
        final int right
    ) {
        int index = indices[left];
        indices[left] = indices[right];
        indices[right] = index;
        int distance = distances[left];
        distances[left] = distances[right];
        distances[right] = distance;
    }
}
