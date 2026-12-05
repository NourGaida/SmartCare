package com.smartcare.api.paging;

import org.bson.Document;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/** One page of rows and the cursor of the next page, {@code null} on the last page. */
public record Page<T>(List<T> rows, String nextCursor) {

    /**
     * Builds a page from up to {@code limit + 1} documents read in sort order: the extra
     * document only proves that a next page exists and is not returned.
     */
    public static <T> Page<T> of(List<Document> documents, int limit, String timeField, Function<Document, T> mapper) {
        boolean more = documents.size() > limit;
        List<Document> kept = more ? documents.subList(0, limit) : documents;
        List<T> rows = new ArrayList<>(kept.size());
        kept.forEach(document -> rows.add(mapper.apply(document)));
        String next = more ? Cursor.after(kept.get(kept.size() - 1), timeField).encode() : null;
        return new Page<>(rows, next);
    }
}
