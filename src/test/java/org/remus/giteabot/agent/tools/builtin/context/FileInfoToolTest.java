package org.remus.giteabot.agent.tools.builtin.context;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.agent.filetransfer.FileTransferService;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.validation.model.ToolResult;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** {@link FileInfoTool} is an adapter: it hands the call to {@link FileTransferService#fileInfo}. */
class FileInfoToolTest {

    @Test
    void delegatesWithTheWorkspaceDirectory() throws Exception {
        FileTransferService transfers = mock(FileTransferService.class);
        Path dir = Path.of("/workspace");
        ToolResult expected = new ToolResult(true, 0, "info", "");
        when(transfers.fileInfo(dir, List.of("logo.png"))).thenReturn(expected);

        ToolResult result = new FileInfoTool(transfers).execute(Workspace.unmanaged(dir), List.of("logo.png"));

        assertThat(result).isSameAs(expected);
    }
}
