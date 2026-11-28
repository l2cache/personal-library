package com.personallibrary.catalog;

import java.util.List;

/**
 * Printed page labels of a book. {@code labels} has one entry per PDF page (index 0 is PDF page 1); an entry is
 * {@code null} when the page has no label. With {@code source = NONE} every entry is {@code null}.
 */
public record PageLabels(PageLabelSource source, List<String> labels) {
}
