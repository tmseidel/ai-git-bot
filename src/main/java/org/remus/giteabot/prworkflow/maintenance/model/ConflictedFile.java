package org.remus.giteabot.prworkflow.maintenance.model;

/**
 * One path the merge of the base branch into the pull request's head left unmerged.
 *
 * @param path   checkout-relative path
 * @param onHead whether the head branch (the pull request) still has the file
 * @param onBase whether the base branch still has the file
 * @param binary whether the file's content is binary (the run hands such a merge over to a human)
 */
public record ConflictedFile(String path, boolean onHead, boolean onBase, boolean binary) {

    /** Whether both sides still have the file, i.e. its content conflicts (not a delete). */
    public boolean contentConflict() {
        return onHead && onBase;
    }
}
