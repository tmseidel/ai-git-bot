package org.remus.giteabot.agent.tools.builtin.context;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.agent.tools.model.ToolResult;
import org.remus.giteabot.review.structured.PublishedReviewLookup;
import org.springframework.beans.factory.ObjectProvider;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GetPrFindingToolTest {

    @Test
    void delegatesFindingReferencesWhenLookupIsAvailable() {
        ObjectProvider<PublishedReviewLookup> provider = mock(ObjectProvider.class);
        PublishedReviewLookup lookup = mock(PublishedReviewLookup.class);
        List<String> references = List.of("O82-1", "O82-F2");
        when(provider.getIfAvailable()).thenReturn(lookup);
        when(lookup.findingsByReferences(references)).thenReturn("matching findings");

        ToolResult result = new GetPrFindingTool(provider).execute(null, references);

        assertThat(result.success()).isTrue();
        assertThat(result.output()).isEqualTo("matching findings");
        verify(lookup).findingsByReferences(references);
    }

    @Test
    void returnsClearFailureWhenLookupIsUnavailable() {
        ObjectProvider<PublishedReviewLookup> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(null);

        ToolResult result = new GetPrFindingTool(provider).execute(null, List.of("O82-1"));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("PR finding lookup is unavailable");
    }

    @Test
    void rejectsEmptyReferencesBeforeResolvingLookup() {
        ObjectProvider<PublishedReviewLookup> provider = mock(ObjectProvider.class);

        ToolResult result = new GetPrFindingTool(provider).execute(null, List.of());

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("requires one or more finding references");
        verify(provider, never()).getIfAvailable();
    }
}
