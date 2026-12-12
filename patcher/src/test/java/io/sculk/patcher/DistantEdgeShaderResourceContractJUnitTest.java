package io.sculk.patcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.sculk.patcher.json.JSONParser;
import io.sculk.patcher.json.JSONValue;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

final class DistantEdgeShaderResourceContractJUnitTest {
    private static final String CONTRACT_RESOURCE =
        "/io/sculk/patcher/exact-26.3-client-resource-pack-contract.json";
    private static final Pattern FRAGMENT_SHADER_IDENTIFIER = Pattern.compile(
        "FRAGMENT_SHADER_ID\\s*=\\s*Identifier\\.fromNamespaceAndPath\\("
            + "\\s*\"([^\"]+)\"\\s*,\\s*\"([^\"]+)\"\\s*\\)",
        Pattern.DOTALL
    );

    @Test
    void exactTwentySixThreeShaderProgramIsVisibleThroughVanillaResourcePack() throws Exception {
        JSONValue.JSONObject patchSet = JSONParser.parse(Files.readString(Path.of(
            "patches", "client", "26.3", "patch-set.json"
        ))).asObject();
        JSONValue.JSONObject contract = resourcePackContract();

        assertEquals(1L, contract.requiredLong("schemaVersion"));
        assertEquals(patchSet.requiredString("minecraftVersion"), contract.requiredString("minecraftVersion"));
        assertEquals(patchSet.requiredString("officialSourceVersion"), contract.requiredString("officialSourceVersion"));
        assertEquals(patchSet.requiredString("expectedOfficialJarSha1"), contract.requiredString("officialJarSha1"));

        JSONValue.JSONObject shaderStep = step(
            JSONParser.parse(Files.readString(Path.of("patches/templates/client-bootstrap.json")))
                .asObject().requiredArray("steps"),
            "inject-client-distant-edge-antialiasing-shader"
        );
        String installedResourcePath = shaderStep.requiredString("target");
        String bridge = Files.readString(Path.of(
            "overlays", "client", "26.3", "src", "main", "java", "io", "sculk", "overlay", "client",
            "render", "SculkDistantEdgePreviewFilterRuntime.java"
        ));
        ShaderIdentifier fragmentShader = fragmentShaderIdentifier(bridge);

        Set<String> exposedNamespaces = new LinkedHashSet<>();
        for (JSONValue namespace : contract.requiredArray("exposedClientResourceNamespaces").values()) {
            exposedNamespaces.add(namespace.asString());
        }

        JSONValue.JSONObject loader = contract.requiredObject("fragmentShaderLoader");
        String loaderResourcePath = String.join(
            "/",
            loader.requiredString("assetRoot"),
            fragmentShader.namespace(),
            loader.requiredString("directory"),
            fragmentShader.path() + loader.requiredString("extension")
        );

        List<String> mismatches = new ArrayList<>();
        if (!exposedNamespaces.contains(fragmentShader.namespace())) {
            mismatches.add(
                "namespace '" + fragmentShader.namespace() + "' from Java program identifier "
                    + fragmentShader.asString() + " is not exposed by the exact-26.3 vanilla resource pack "
                    + exposedNamespaces
            );
        }
        if (!installedResourcePath.equals(loaderResourcePath)) {
            mismatches.add(
                "patch-set installs '" + installedResourcePath + "' but the exact-26.3 fragment loader resolves "
                    + fragmentShader.asString() + " to '" + loaderResourcePath + "'"
            );
        }

        assertTrue(
            mismatches.isEmpty(),
            () -> "Exact-26.3 distant-edge shader resource contract mismatch: "
                + String.join("; ", mismatches)
                + ". Program identifier=" + fragmentShader.asString()
                + ", patch target=" + installedResourcePath
                + ", loader path=" + loaderResourcePath
                + ", exposed namespaces=" + exposedNamespaces
        );
    }

    private static JSONValue.JSONObject resourcePackContract() throws Exception {
        InputStream input = DistantEdgeShaderResourceContractJUnitTest.class.getResourceAsStream(CONTRACT_RESOURCE);
        if (input == null) {
            throw new AssertionError("Missing exact-26.3 resource-pack contract " + CONTRACT_RESOURCE);
        }
        try (input) {
            return JSONParser.parse(new String(input.readAllBytes(), StandardCharsets.UTF_8)).asObject();
        }
    }

    private static ShaderIdentifier fragmentShaderIdentifier(final String bridge) {
        Matcher matcher = FRAGMENT_SHADER_IDENTIFIER.matcher(bridge);
        if (!matcher.find()) {
            throw new AssertionError("Missing exact FRAGMENT_SHADER_ID Identifier.fromNamespaceAndPath declaration");
        }
        return new ShaderIdentifier(matcher.group(1), matcher.group(2));
    }

    private static JSONValue.JSONObject step(final JSONValue.JSONArray steps, final String id) {
        return steps.values().stream()
            .map(JSONValue::asObject)
            .filter(candidate -> id.equals(candidate.requiredString("id")))
            .findFirst()
            .orElseThrow(() -> new AssertionError("Missing patch step " + id));
    }

    private record ShaderIdentifier(String namespace, String path) {
        private String asString() {
            return this.namespace + ":" + this.path;
        }
    }
}
