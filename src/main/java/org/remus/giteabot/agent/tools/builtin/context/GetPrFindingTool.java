package org.remus.giteabot.agent.tools.builtin.context;

import lombok.RequiredArgsConstructor;
import org.remus.giteabot.agent.tools.builtin.WorkspaceTool;
import org.remus.giteabot.agent.tools.model.ToolResult;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.review.structured.PublishedReviewLookup;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

/** Reads only the published PR findings named by their public references. */
@Component
@RequiredArgsConstructor
public class GetPrFindingTool implements WorkspaceTool {

    private final ObjectProvider<PublishedReviewLookup> lookupProvider;

    @Override
    public Set<String> names() {
        return Set.of("get-pr-finding");
    }

    @Override
    public ToolResult execute(Workspace workspace, List<String> arguments) {
        if (arguments == null || arguments.isEmpty()) {
            return ToolResult.failure("get-pr-finding requires one or more finding references");
        }
        PublishedReviewLookup lookup = lookupProvider.getIfAvailable();
        if (lookup == null) {
            return ToolResult.failure("PR finding lookup is unavailable in this execution context");
        }
        return new ToolResult(true, 0, lookup.findingsByReferences(arguments), "");
    }
}
