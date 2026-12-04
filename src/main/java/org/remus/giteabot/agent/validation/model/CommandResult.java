package org.remus.giteabot.agent.validation.model;

/**
 * Result of running an external command (e.g. {@code git clone}).
 */
public record CommandResult(boolean success, String output) {}

