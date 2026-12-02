package org.remus.giteabot.agent.tools.builtin.context;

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
public class FileInfoTool implements WorkspaceTool {

    private final FileTransferService fileTransferService;

    @Override
    public Set<String> names() {
        return Set.of("file-info");
    }

    @Override
    public ToolResult execute(Workspace workspace, List<String> arguments) throws IOException {
        return fileTransferService.fileInfo(workspace.path(), arguments);
    }
}
