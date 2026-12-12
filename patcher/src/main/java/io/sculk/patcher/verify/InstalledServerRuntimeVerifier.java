package io.sculk.patcher.verify;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.io.SHA256Hasher;
import io.sculk.patcher.server.ServerDistributionVerifier;
import io.sculk.patcher.server.ServerInstallManifest;
import io.sculk.patcher.server.ServerManagedFilePolicy;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

final class InstalledServerRuntimeVerifier {
    private final SHA256Hasher sha256Hasher;

    InstalledServerRuntimeVerifier(final SHA256Hasher sha256Hasher) {
        this.sha256Hasher = sha256Hasher;
    }

    List<VerificationFinding> verify(final Optional<Path> requestedDirectory, final String version) {
        if (requestedDirectory.isEmpty()) {
            return List.of(new VerificationFinding(
                VerificationSeverity.WARN,
                "installed-server",
                "no server destination was selected for installed-server verification",
                "--server-dir <path>",
                "not requested"
            ));
        }
        Path directory = requestedDirectory.orElseThrow();
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            return List.of(fail("missing", "server destination is missing", directory.toString(), "missing"));
        }
        List<VerificationFinding> findings = new ArrayList<>();
        Path transactionRoot = directory.getParent().resolve(
            "." + directory.getFileName() + ".sculk-install-transaction"
        );
        if (Files.exists(transactionRoot, LinkOption.NOFOLLOW_LINKS)) {
            Path journal = transactionRoot.resolve("transaction.json");
            if (!Files.isRegularFile(journal, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(journal)) {
                return List.of(fail(
                    "ambiguous-transaction",
                    "interrupted server transaction has no trusted Sculk journal",
                    "regular transaction.json",
                    "missing or linked"
                ));
            }
            findings.add(new VerificationFinding(
                VerificationSeverity.WARN,
                "installed-server-recoverable",
                "a journalled Sculk server transaction will be recovered by the next server install",
                "no active transaction",
                transactionRoot.toString()
            ));
        }
        Path manifestPath = directory.resolve(ServerManagedFilePolicy.INSTALL_MANIFEST);
        if (!Files.isRegularFile(manifestPath, LinkOption.NOFOLLOW_LINKS)
            || Files.isSymbolicLink(manifestPath)) {
            findings.add(fail(
                "user-owned",
                "server destination has no Sculk-owned install manifest",
                ServerManagedFilePolicy.INSTALL_MANIFEST,
                "missing or linked"
            ));
            return List.copyOf(findings);
        }
        try {
            ServerInstallManifest manifest = ServerInstallManifest.read(manifestPath);
            if (!version.equals(manifest.minecraftVersion()) || !"server".equals(manifest.target())) {
                findings.add(fail(
                    "stale",
                    "Sculk-owned server manifest targets another exact version",
                    version + "/server",
                    manifest.minecraftVersion() + "/" + manifest.target()
                ));
                return List.copyOf(findings);
            }
            new ServerDistributionVerifier(this.sha256Hasher).verify(
                directory,
                version,
                manifest.platform(),
                manifest.runtimeSHA256(),
                false
            );
            findings.add(new VerificationFinding(
                VerificationSeverity.PASS,
                "installed-server",
                "Sculk-owned server manifest and managed files are valid",
                version + "/server",
                manifest.runtimeSHA256()
            ));
            return List.copyOf(findings);
        } catch (PatcherException exception) {
            findings.add(fail(
                "modified-or-incompatible",
                "Sculk-owned server state failed manifest/content verification",
                "valid managed Sculk server distribution",
                exception.getMessage()
            ));
            return List.copyOf(findings);
        }
    }

    private static VerificationFinding fail(
        final String state,
        final String reason,
        final String expected,
        final String actual
    ) {
        return new VerificationFinding(VerificationSeverity.FAIL, "installed-server-" + state, reason, expected, actual);
    }
}
