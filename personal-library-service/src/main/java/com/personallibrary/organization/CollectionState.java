package com.personallibrary.organization;

/**
 * Whether a collection can say which books it holds. A collection that cannot holds none until the owner repairs it:
 * a saved search must never silently turn into a different, broader one.
 */
public enum CollectionState {
    /** Manual, or smart with readable criteria whose references all exist. */
    OK,
    /** Smart, and some tag, author or category in its criteria no longer exists. Membership is empty. */
    NEEDS_ATTENTION,
    /** Smart, and the stored criteria cannot be read by this version. Membership is empty. */
    UNREADABLE
}
