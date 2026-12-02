package org.remus.giteabot.agent.tools.builtin.file;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.agent.filetransfer.FileTransferService;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.validation.model.ToolResult;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link DownloadFileTool} and {@link UploadFileTool} are adapters: the transfer and its allow-lists
 * are {@link FileTransferService}, tested on its own.
 */
class FileTransferToolsTest {

    private final FileTransferService transfers = mock(FileTransferService.class);
    private final Workspace workspace = Workspace.unmanaged(Path.of("/workspace"));

    @Test
    void downloadFile_delegatesToTheTransferService() throws Exception {
        ToolResult expected = new ToolResult(true, 0, "downloaded", "");
        when(transfers.download(workspace, List.of("https://example.com/a.png", "a.png"))).thenReturn(expected);

        ToolResult result = new DownloadFileTool(transfers)
                .execute(workspace, List.of("https://example.com/a.png", "a.png"));

        assertThat(result).isSameAs(expected);
    }

    @Test
    void uploadFile_delegatesToTheTransferService() throws Exception {
        ToolResult expected = new ToolResult(true, 0, "uploaded", "");
        when(transfers.upload(workspace, List.of("a.png"))).thenReturn(expected);

        ToolResult result = new UploadFileTool(transfers).execute(workspace, List.of("a.png"));

        assertThat(result).isSameAs(expected);
    }
}
