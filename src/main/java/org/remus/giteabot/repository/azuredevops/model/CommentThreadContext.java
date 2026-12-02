package org.remus.giteabot.repository.azuredevops.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Data;

// https://learn.microsoft.com/en-us/rest/api/azure/devops/git/pull-request-threads/create?view=azure-devops-rest-6.0&tabs=HTTP#commentthreadcontext
@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public class CommentThreadContext {
    private String filePath;
    private CommentPosition leftFileStart;
    private CommentPosition leftFileEnd;
    private CommentPosition rightFileStart;
    private CommentPosition rightFileEnd;
}
