package org.remus.giteabot.agent.tools.builtin.file;

import lombok.RequiredArgsConstructor;
import org.remus.giteabot.agent.filetransfer.FileTransferService;
import org.remus.giteabot.agent.tools.builtin.WorkspaceTool;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.validation.model.ToolResult;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.List;
import java.util.Set;

@Component
@RequiredArgsConstructor
public class DownloadFileTool implements WorkspaceTool {

    private final FileTransferService fileTransferService;

    @Override
    public Set<String> names() {
        return Set.of("download-file");
    }

    @Override
    public ToolResult execute(Workspace workspace, List<String> arguments) throws IOException {
        return fileTransferService.download(workspace, arguments);
    }
}
