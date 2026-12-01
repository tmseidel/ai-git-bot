package org.remus.giteabot.azuredevops;

import java.util.HashMap;
import java.util.Map;

/** Builds the raw Azure DevOps Service Hook bodies shared by the translator tests. */
final class AzureDevopsServiceHookPayloads {

    /**
     * The Service Hook envelope's {@code resourceContainers} for the organization {@code contoso}.
     * The organization is resolved from {@code collection.baseUrl}, which ends at the collection
     * by definition.
     */
    static final Map<String, Object> RESOURCE_CONTAINERS = Map.of(
            "collection", Map.of("id", "c12d0eb8-e382-443b-9f9c-c52cba5014c2",
                    "baseUrl", "https://dev.azure.com/contoso/"),
            "project", Map.of("id", "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
                    "baseUrl", "https://dev.azure.com/contoso/"));

    private AzureDevopsServiceHookPayloads() {
    }

}
