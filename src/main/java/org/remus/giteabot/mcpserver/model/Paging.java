package org.remus.giteabot.mcpserver.model;

/** Page and page size of the MCP tools that return pages. */
public final class Paging {

    /** Rows per page when a caller names no size, as on the Workflow runs page. */
    public static final int DEFAULT_SIZE = 20;

    /** The largest page; larger sizes are lowered to it, as on the Workflow runs page. */
    public static final int MAX_SIZE = 100;

    private Paging() {
    }

    /** The 1-based page, 1 when absent. */
    public static int page(Integer page) {
        return page == null ? 1 : page;
    }

    /** The page size: {@link #DEFAULT_SIZE} when absent, at most {@link #MAX_SIZE}. */
    public static int size(Integer size) {
        return size == null ? DEFAULT_SIZE : Math.min(size, MAX_SIZE);
    }
}
