package io.sculk.patcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreeScanner;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.tools.JavaCompiler;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;

final class DistantEdgeTemporalHistoryJUnitTest {
    private static final String RENDERER_SOURCE =
        "overlays/client/26.3/src/main/java/io/sculk/overlay/client/render/SculkDistantEdgePreviewFilterRuntime.java";
    private static final String SHADER_SOURCE =
        "patches/templates/render/shaders/core/distant_edge_antialias.fsh";

    @Test
    void realSceneCompositionReadsPreviousFrameBeforeWritingNextFrame() throws Exception {
        Path source = locateRepositoryRoot().resolve(RENDERER_SOURCE);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler, "Temporal composition test requires a full JDK");

        TemporalCompositionScanner scanner = new TemporalCompositionScanner();
        try (StandardJavaFileManager fileManager = compiler.getStandardFileManager(
            null,
            null,
            StandardCharsets.UTF_8
        )) {
            JavacTask task = (JavacTask) compiler.getTask(
                null,
                fileManager,
                null,
                List.of("-proc:none"),
                null,
                fileManager.getJavaFileObjects(source)
            );
            for (CompilationUnitTree unit : task.parse()) {
                scanner.scan(unit, false);
            }
        }

        assertEquals(
            List.of(
                "target=scratch.color",
                "read=current.color",
                "read=previous.color",
                "uniform=reprojection",
                "draw=scratch.color",
                "write=main.color",
                "write=next-history.color"
            ),
            scanner.events,
            "A temporal pass must consume prior history before draw and publish the same result to the screen and next history"
        );
    }

    @Test
    void worldRenderAndTemporalResolveUseTheSameJitteredProjection() throws Exception {
        Path source = locateRepositoryRoot().resolve(RENDERER_SOURCE);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler, "Temporal projection test requires a full JDK");

        ProjectionFlowScanner scanner = new ProjectionFlowScanner();
        try (StandardJavaFileManager fileManager = compiler.getStandardFileManager(
            null,
            null,
            StandardCharsets.UTF_8
        )) {
            JavacTask task = (JavacTask) compiler.getTask(
                null,
                fileManager,
                null,
                List.of("-proc:none"),
                null,
                fileManager.getJavaFileObjects(source)
            );
            for (CompilationUnitTree unit : task.parse()) {
                scanner.scan(unit, false);
            }
        }

        assertEquals(
            List.of("world=jittered-projection", "resolve=jittered-projection"),
            scanner.events,
            "The world draw and temporal reprojection must consume the same subpixel-jittered projection"
        );
    }

    @Test
    void currentClipReprojectionMatchesDirectPreviousCameraProjection() throws Exception {
        String renderer = Files.readString(locateRepositoryRoot().resolve(RENDERER_SOURCE));
        String normalized = renderer.replaceAll("\\s+", "");
        assertTrue(
            normalized.contains("doubledeltaX=camera.pos.x-previousCameraX;")
                && normalized.contains("doubledeltaY=camera.pos.y-previousCameraY;")
                && normalized.contains("doubledeltaZ=camera.pos.z-previousCameraZ;"),
            "Reprojection translation must be current camera position minus previous camera position"
        );
        assertTrue(
            normalized.contains(
                ".set(previousProjection)"
                    + ".mul(previousViewRotation)"
                    + ".translate((float)deltaX,(float)deltaY,(float)deltaZ)"
                    + ".mul(newMatrix4f(camera.viewRotationMatrix).invert())"
                    + ".mul(newMatrix4f(projectionMatrix).invert())"
            ),
            "Production reprojection must remain Pprev * Vprev * T(current-previous) * inverse(Vcurrent) * inverse(Pcurrent)"
        );

        double[] previousCamera = {8.0, -3.0, 5.0};
        double[] currentCamera = {8.7, -2.8, 4.4};
        double[][] previousProjection = perspective(Math.toRadians(71.0), 16.0 / 9.0, 0.05, 1024.0, -0.00031, 0.00019);
        double[][] currentProjection = perspective(Math.toRadians(71.0), 16.0 / 9.0, 0.05, 1024.0, 0.00027, -0.00023);
        double[][] previousViewRotation = viewRotation(0.12, -0.04);
        double[][] currentViewRotation = viewRotation(0.20, 0.03);
        double[][] reprojection = matrixMultiply(
            previousProjection,
            previousViewRotation,
            translation(
                currentCamera[0] - previousCamera[0],
                currentCamera[1] - previousCamera[1],
                currentCamera[2] - previousCamera[2]
            ),
            matrixInverse(currentViewRotation),
            matrixInverse(currentProjection)
        );

        double[][] worldPoints = {
            {0.0, 0.0, -20.0},
            {4.0, 2.0, -60.0},
            {-12.0, -5.0, -110.0},
            {30.0, 6.0, -200.0}
        };
        for (double[] worldPoint : worldPoints) {
            double[] currentRelative = {
                worldPoint[0] - currentCamera[0],
                worldPoint[1] - currentCamera[1],
                worldPoint[2] - currentCamera[2],
                1.0
            };
            double[] previousRelative = {
                worldPoint[0] - previousCamera[0],
                worldPoint[1] - previousCamera[1],
                worldPoint[2] - previousCamera[2],
                1.0
            };
            double[] currentClip = transform(matrixMultiply(currentProjection, currentViewRotation), currentRelative);
            double[] reprojectedClip = transform(reprojection, currentClip);
            double[] directPreviousClip = transform(
                matrixMultiply(previousProjection, previousViewRotation),
                previousRelative
            );
            assertSameNdc(directPreviousClip, reprojectedClip);
        }
    }

    @Test
    void temporalNeighborhoodRejectsCorrelatedGreenSnowOutlier() throws Exception {
        String shader = Files.readString(locateRepositoryRoot().resolve(SHADER_SOURCE));
        assertTrue(
            !shader.contains("vec3 clampedHistory = clamp(history, localMinimum, localMaximum);"),
            "Production history still uses the phase-sensitive component-wise RGB box clamp"
        );
        assertTrue(
            shader.contains("rgbToYCoCg(history)")
                && shader.contains("yCoCgToRgb(clippedHistoryYCoCg)"),
            "Production history clipping must preserve correlated luminance and chroma"
        );

        double gamma = shaderConstant(shader, "TEMPORAL_VARIANCE_GAMMA");
        double[] green = {0.08, 0.55, 0.08};
        double[] snow = {0.92, 0.96, 1.00};
        double[][] neighborhood = {green, green, green, green, green, snow, snow, snow, snow};
        double[] staleHistory = {0.92, 0.55, 1.00};
        double[] rgbMinimum = {Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY};
        double[] rgbMaximum = {Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY};
        double[] mean = new double[3];
        double[] secondMoment = new double[3];
        for (double[] color : neighborhood) {
            double[] transformed = rgbToYCoCg(color);
            for (int channel = 0; channel < 3; channel++) {
                rgbMinimum[channel] = Math.min(rgbMinimum[channel], color[channel]);
                rgbMaximum[channel] = Math.max(rgbMaximum[channel], color[channel]);
                mean[channel] += transformed[channel] / neighborhood.length;
                secondMoment[channel] += transformed[channel] * transformed[channel] / neighborhood.length;
            }
        }

        double[] rgbBoxResult = clampVector(staleHistory, rgbMinimum, rgbMaximum);
        for (int channel = 0; channel < 3; channel++) {
            assertEquals(
                staleHistory[channel],
                rgbBoxResult[channel],
                0.0,
                "The regression fixture must expose an outlier that RGB min/max fails to reject"
            );
        }

        double[] deviation = new double[3];
        double[] clipMinimum = new double[3];
        double[] clipMaximum = new double[3];
        for (int channel = 0; channel < 3; channel++) {
            deviation[channel] = Math.sqrt(Math.max(0.0, secondMoment[channel] - mean[channel] * mean[channel]));
            clipMinimum[channel] = mean[channel] - gamma * deviation[channel];
            clipMaximum[channel] = mean[channel] + gamma * deviation[channel];
        }
        double[] clippedYCoCg = clampVector(rgbToYCoCg(staleHistory), clipMinimum, clipMaximum);
        double[] varianceResult = clampVector(yCoCgToRgb(clippedYCoCg), rgbMinimum, rgbMaximum);
        double oldDistance = distanceToSegment(staleHistory, green, snow);
        double newDistance = distanceToSegment(varianceResult, green, snow);
        assertTrue(
            newDistance <= oldDistance * 0.5,
            "Variance clipping must halve the correlated-colour outlier distance; old="
                + oldDistance + ", new=" + newDistance
        );
    }

    @Test
    void temporalVarianceBoundsStayTightOnFlatRegionsAndPreserveDetailedHistory() throws Exception {
        String shader = Files.readString(locateRepositoryRoot().resolve(SHADER_SOURCE));
        double baseGamma = shaderConstant(shader, "TEMPORAL_VARIANCE_GAMMA");
        double maximumGamma = shaderConstant(shader, "TEMPORAL_VARIANCE_GAMMA_MAX");
        double adaptStart = shaderConstant(shader, "TEMPORAL_VARIANCE_ADAPT_START");
        double adaptEnd = shaderConstant(shader, "TEMPORAL_VARIANCE_ADAPT_END");

        assertTrue(maximumGamma >= baseGamma * 1.75 && maximumGamma <= baseGamma * 2.25,
            "Detailed regions need a bounded but materially wider history interval");
        assertTrue(adaptStart > 0.0 && adaptEnd > adaptStart,
            "Variance adaptation thresholds must form a positive interval");
        assertTrue(Pattern.compile(
            "float\\s+varianceGamma\\s*=\\s*mix\\s*\\(\\s*TEMPORAL_VARIANCE_GAMMA\\s*,"
                + "\\s*TEMPORAL_VARIANCE_GAMMA_MAX\\s*,\\s*smoothstep\\s*\\("
                + "\\s*TEMPORAL_VARIANCE_ADAPT_START\\s*,\\s*TEMPORAL_VARIANCE_ADAPT_END\\s*,"
                + "\\s*neighborhoodDeviation\\.x\\s*\\)\\s*\\)\\s*;"
        ).matcher(shader).find(), "Production clipping must adapt from Y-channel neighborhood variance");
        assertTrue(shader.contains("neighborhoodMean - varianceGamma * neighborhoodDeviation")
                && shader.contains("neighborhoodMean + varianceGamma * neighborhoodDeviation"),
            "The adaptive interval must bound the production history sample");

        double quietDeviation = adaptStart * 0.5;
        double quietGamma = baseGamma + (maximumGamma - baseGamma)
            * smoothstep(adaptStart, adaptEnd, quietDeviation);
        assertEquals(baseGamma, quietGamma, 1.0E-12,
            "Flat regions must retain the frost-resistant base clipping interval");

        double greenSnowDeviation = adaptEnd;
        double detailedGamma = baseGamma + (maximumGamma - baseGamma)
            * smoothstep(adaptStart, adaptEnd, greenSnowDeviation);
        double neighborhoodMeanLuma = 0.55;
        double validHistoryLuma = neighborhoodMeanLuma
            + greenSnowDeviation * (baseGamma + (maximumGamma - baseGamma) * 0.5);
        double fixedResult = Math.min(validHistoryLuma,
            neighborhoodMeanLuma + baseGamma * greenSnowDeviation);
        double adaptiveResult = Math.min(validHistoryLuma,
            neighborhoodMeanLuma + detailedGamma * greenSnowDeviation);

        assertEquals(validHistoryLuma, adaptiveResult, 1.0E-12,
            "High-variance green/snow detail must preserve valid integrated history");
        assertTrue(adaptiveResult > fixedResult,
            "The regression fixture must expose history rejected by the former fixed gamma");
    }

    private static double shaderConstant(final String shader, final String name) {
        Matcher matcher = Pattern.compile(
            "const\\s+float\\s+" + Pattern.quote(name) + "\\s*=\\s*([0-9.]+)"
        ).matcher(shader);
        assertTrue(matcher.find(), "Cannot locate production constant " + name);
        return Double.parseDouble(matcher.group(1));
    }

    private static double smoothstep(final double edge0, final double edge1, final double value) {
        double normalized = Math.max(0.0, Math.min(1.0, (value - edge0) / (edge1 - edge0)));
        return normalized * normalized * (3.0 - 2.0 * normalized);
    }

    private static double mix(final double from, final double to, final double weight) {
        return from * (1.0 - weight) + to * weight;
    }

    private static double[] rgbToYCoCg(final double[] color) {
        return new double[] {
            color[0] * 0.25 + color[1] * 0.5 + color[2] * 0.25,
            (color[0] - color[2]) * 0.5,
            color[1] * 0.5 - (color[0] + color[2]) * 0.25
        };
    }

    private static double[] yCoCgToRgb(final double[] color) {
        double temporary = color[0] - color[2];
        return new double[] {temporary + color[1], color[0] + color[2], temporary - color[1]};
    }

    private static double[] clampVector(final double[] value, final double[] minimum, final double[] maximum) {
        double[] result = new double[3];
        for (int channel = 0; channel < 3; channel++) {
            result[channel] = Math.max(minimum[channel], Math.min(maximum[channel], value[channel]));
        }
        return result;
    }

    private static double distanceToSegment(final double[] point, final double[] start, final double[] end) {
        double lengthSquared = 0.0;
        double projection = 0.0;
        for (int channel = 0; channel < 3; channel++) {
            double direction = end[channel] - start[channel];
            lengthSquared += direction * direction;
            projection += (point[channel] - start[channel]) * direction;
        }
        double weight = Math.max(0.0, Math.min(1.0, projection / lengthSquared));
        double distanceSquared = 0.0;
        for (int channel = 0; channel < 3; channel++) {
            double difference = point[channel] - mix(start[channel], end[channel], weight);
            distanceSquared += difference * difference;
        }
        return Math.sqrt(distanceSquared);
    }

    private static double[][] perspective(
        final double fieldOfView,
        final double aspect,
        final double near,
        final double far,
        final double jitterX,
        final double jitterY
    ) {
        double scale = 1.0 / Math.tan(fieldOfView * 0.5);
        return new double[][] {
            {scale / aspect, 0.0, jitterX, 0.0},
            {0.0, scale, jitterY, 0.0},
            {0.0, 0.0, (far + near) / (near - far), (2.0 * far * near) / (near - far)},
            {0.0, 0.0, -1.0, 0.0}
        };
    }

    private static double[][] viewRotation(final double yaw, final double pitch) {
        double cosineYaw = Math.cos(yaw);
        double sineYaw = Math.sin(yaw);
        double cosinePitch = Math.cos(pitch);
        double sinePitch = Math.sin(pitch);
        double[][] yawRotation = {
            {cosineYaw, 0.0, -sineYaw, 0.0},
            {0.0, 1.0, 0.0, 0.0},
            {sineYaw, 0.0, cosineYaw, 0.0},
            {0.0, 0.0, 0.0, 1.0}
        };
        double[][] pitchRotation = {
            {1.0, 0.0, 0.0, 0.0},
            {0.0, cosinePitch, sinePitch, 0.0},
            {0.0, -sinePitch, cosinePitch, 0.0},
            {0.0, 0.0, 0.0, 1.0}
        };
        return matrixMultiply(pitchRotation, yawRotation);
    }

    private static double[][] translation(final double x, final double y, final double z) {
        return new double[][] {
            {1.0, 0.0, 0.0, x},
            {0.0, 1.0, 0.0, y},
            {0.0, 0.0, 1.0, z},
            {0.0, 0.0, 0.0, 1.0}
        };
    }

    private static double[][] matrixMultiply(final double[][] first, final double[][]... remaining) {
        double[][] result = first;
        for (double[][] next : remaining) {
            double[][] product = new double[4][4];
            for (int row = 0; row < 4; row++) {
                for (int column = 0; column < 4; column++) {
                    for (int index = 0; index < 4; index++) {
                        product[row][column] += result[row][index] * next[index][column];
                    }
                }
            }
            result = product;
        }
        return result;
    }

    private static double[] transform(final double[][] matrix, final double[] vector) {
        double[] result = new double[4];
        for (int row = 0; row < 4; row++) {
            for (int column = 0; column < 4; column++) {
                result[row] += matrix[row][column] * vector[column];
            }
        }
        return result;
    }

    private static double[][] matrixInverse(final double[][] matrix) {
        double[][] augmented = new double[4][8];
        for (int row = 0; row < 4; row++) {
            System.arraycopy(matrix[row], 0, augmented[row], 0, 4);
            augmented[row][row + 4] = 1.0;
        }
        for (int column = 0; column < 4; column++) {
            int pivot = column;
            for (int row = column + 1; row < 4; row++) {
                if (Math.abs(augmented[row][column]) > Math.abs(augmented[pivot][column])) {
                    pivot = row;
                }
            }
            assertTrue(Math.abs(augmented[pivot][column]) > 1.0E-12, "Reprojection test matrix is singular");
            double[] swap = augmented[column];
            augmented[column] = augmented[pivot];
            augmented[pivot] = swap;
            double divisor = augmented[column][column];
            for (int index = 0; index < 8; index++) {
                augmented[column][index] /= divisor;
            }
            for (int row = 0; row < 4; row++) {
                if (row == column) {
                    continue;
                }
                double factor = augmented[row][column];
                for (int index = 0; index < 8; index++) {
                    augmented[row][index] -= factor * augmented[column][index];
                }
            }
        }
        double[][] inverse = new double[4][4];
        for (int row = 0; row < 4; row++) {
            System.arraycopy(augmented[row], 4, inverse[row], 0, 4);
        }
        return inverse;
    }

    private static void assertSameNdc(final double[] expectedClip, final double[] actualClip) {
        for (int axis = 0; axis < 3; axis++) {
            assertEquals(
                expectedClip[axis] / expectedClip[3],
                actualClip[axis] / actualClip[3],
                1.0E-9,
                "Reprojected NDC axis " + axis + " differs from direct previous-camera projection"
            );
        }
    }

    private static Path locateRepositoryRoot() {
        Path cursor = Path.of("").toAbsolutePath().normalize();
        while (cursor != null) {
            if (Files.isRegularFile(cursor.resolve(RENDERER_SOURCE))) {
                return cursor;
            }
            cursor = cursor.getParent();
        }
        throw new IllegalStateException("Cannot locate " + RENDERER_SOURCE);
    }

    private static final class ProjectionFlowScanner extends TreeScanner<Void, Boolean> {
        private final List<String> events = new ArrayList<>();

        @Override
        public Void visitMethod(final MethodTree method, final Boolean ignored) {
            if (method.getName().contentEquals("renderAndApply")) {
                scan(method.getBody(), true);
            }
            return null;
        }

        @Override
        public Void visitMethodInvocation(final MethodInvocationTree invocation, final Boolean insideRender) {
            if (!Boolean.TRUE.equals(insideRender)) {
                return super.visitMethodInvocation(invocation, insideRender);
            }
            String call = invocation.getMethodSelect().toString();
            List<? extends com.sun.source.tree.ExpressionTree> arguments = invocation.getArguments();
            if (call.equals("camera.projectionMatrix.set")
                && arguments.size() == 1
                && arguments.get(0).toString().equals("jitteredProjection")) {
                events.add("world=jittered-projection");
            } else if (call.equals("apply")
                && arguments.size() >= 4
                && arguments.get(3).toString().equals("jitteredProjection")) {
                events.add("resolve=jittered-projection");
            }
            return super.visitMethodInvocation(invocation, insideRender);
        }
    }

    private static final class TemporalCompositionScanner extends TreeScanner<Void, Boolean> {
        private final List<String> events = new ArrayList<>();

        @Override
        public Void visitMethod(final MethodTree method, final Boolean ignored) {
            if (method.getName().contentEquals("apply")) {
                scan(method.getBody(), true);
            }
            return null;
        }

        @Override
        public Void visitMethodInvocation(final MethodInvocationTree invocation, final Boolean insideApply) {
            if (!Boolean.TRUE.equals(insideApply)) {
                return super.visitMethodInvocation(invocation, insideApply);
            }

            String call = invocation.getMethodSelect().toString();
            List<? extends com.sun.source.tree.ExpressionTree> arguments = invocation.getArguments();
            if (call.equals("encoder.createRenderPass")
                && arguments.size() >= 2
                && arguments.get(1).toString().equals("scratchTarget.getColorTextureView()")) {
                events.add("target=scratch.color");
            } else if (call.equals("pass.setUniform") && arguments.size() == 3) {
                String sampler = arguments.get(0).toString();
                String texture = arguments.get(1).toString();
                if (sampler.equals("\"InSampler\"") && texture.equals("mainTarget.getColorTextureView()")) {
                    events.add("read=current.color");
                } else if (sampler.equals("\"HistorySampler\"")
                    && texture.toLowerCase().contains("history")
                    && texture.endsWith("getColorTextureView()")) {
                    events.add("read=previous.color");
                }
            } else if (call.equals("pass.setUniform")
                && arguments.size() == 2
                && arguments.get(0).toString().equals("\"TemporalData\"")
                && arguments.get(1).toString().contains("temporalBuffer")) {
                events.add("uniform=reprojection");
            } else if (call.equals("pass.draw")) {
                events.add("draw=scratch.color");
            } else if (call.equals("encoder.copyTextureToTexture") && arguments.size() >= 2) {
                String source = arguments.get(0).toString();
                String destination = arguments.get(1).toString();
                if (source.equals("scratchTarget.getColorTexture()")
                    && destination.equals("mainTarget.getColorTexture()")) {
                    events.add("write=main.color");
                } else if (source.equals("scratchTarget.getColorTexture()")
                    && destination.toLowerCase().contains("history")
                    && destination.endsWith("getColorTexture()")) {
                    events.add("write=next-history.color");
                }
            }
            return super.visitMethodInvocation(invocation, insideApply);
        }
    }
}
