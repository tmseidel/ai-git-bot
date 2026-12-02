package org.remus.giteabot.agent.tools;

import org.remus.giteabot.config.AgentConfigProperties;

import java.util.List;
import java.util.Optional;

/**
 * Knows which configuration the file-transfer tools need before they can do anything: both refuse
 * every request while their host (and, for uploads, path) allowlist is empty.
 */
final class FileTransferRequirements {

    private final AgentConfigProperties agentConfig;

    FileTransferRequirements(AgentConfigProperties agentConfig) {
        this.agentConfig = agentConfig;
    }

    /** The still-empty property {@code name} (already normalized) needs; empty for any other tool. */
    Optional<String> missingConfiguration(String name) {
        var transfer = agentConfig.getFileTransfer();
        return switch (name) {
            case "download-file" -> isEmpty(transfer.getDownload().getAllowedHosts())
                    ? Optional.of("agent.file-transfer.download.allowed-hosts") : Optional.empty();
            case "upload-file" -> isEmpty(transfer.getUpload().getAllowedHosts())
                    ? Optional.of("agent.file-transfer.upload.allowed-hosts")
                    : isEmpty(transfer.getUpload().getAllowedPaths())
                    ? Optional.of("agent.file-transfer.upload.allowed-paths") : Optional.empty();
            default -> Optional.empty();
        };
    }

    private static boolean isEmpty(List<String> values) {
        return values == null || values.stream().allMatch(v -> v == null || v.isBlank());
    }
}
