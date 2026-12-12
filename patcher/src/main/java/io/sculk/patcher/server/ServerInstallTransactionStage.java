package io.sculk.patcher.server;

enum ServerInstallTransactionStage {
    STAGING_VALIDATED,
    BACKUP_COMPLETE,
    MANAGED_FILES_PUBLISHED,
    MANIFEST_PUBLISHED,
    PUBLICATION_VALIDATED,
    COMMIT_RECORDED
}
