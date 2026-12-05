package com.smartcare.api;

import com.smartcare.api.paging.Page;
import com.smartcare.api.paging.PageQuery;
import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObjectBuilder;
import jakarta.json.JsonValue;

import java.util.function.Function;

/** JSON shape shared by every bounded list: rows, the window that was applied, the next cursor. */
final class PageJson {

    private PageJson() {
    }

    static <T> JsonObjectBuilder of(String key, Page<T> page, PageQuery query, Function<T, JsonValue> row) {
        JsonArrayBuilder rows = Json.createArrayBuilder();
        page.rows().forEach(item -> rows.add(row.apply(item)));
        JsonObjectBuilder body = Json.createObjectBuilder().add(key, rows);
        if (query.hasWindow()) {
            body.add("window", Json.createObjectBuilder()
                    .add("from", query.from().toString()).add("to", query.to().toString()));
        } else {
            body.addNull("window");
        }
        if (page.nextCursor() == null) {
            body.addNull("nextCursor");
        } else {
            body.add("nextCursor", page.nextCursor());
        }
        return body;
    }
}
