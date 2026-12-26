package org.remus.giteabot.review.structured.model;

/**
 * A line of the pull request head that the pull request's diff shows.
 *
 * @param path      repository-relative path of the file at the head
 * @param oldPath   the file's path before the change; differs from {@code path} for a renamed file
 * @param number    line of the head, 1-based
 * @param oldNumber the same line in the base, or {@code null} when the pull request added it
 * @param length    number of characters of the line
 */
public record DiffLine(String path, String oldPath, int number, Integer oldNumber, int length) {
}
