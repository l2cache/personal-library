package com.personallibrary.organization;

/** How the books of a collection are decided. */
public enum CollectionKind {
    /** The owner puts books in and takes them out; the order is the owner's. */
    MANUAL,
    /** The books are whatever the saved criteria match when the collection is read. */
    SMART
}
