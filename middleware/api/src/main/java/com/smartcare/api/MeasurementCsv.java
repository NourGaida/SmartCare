package com.smartcare.api;

import com.smartcare.api.paging.Cursor;
import com.smartcare.api.paging.Page;
import com.smartcare.api.paging.PageQuery;
import com.smartcare.api.persistence.Measurement;
import com.smartcare.api.persistence.MeasurementRepository;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;

/**
 * Server-side CSV export of one patient's measurements in a window of at most 7 days. Rows are
 * read and written one page at a time, oldest first, so memory does not grow with the window.
 * The columns are those of the PWAs' former browser export ({@code shared/domain.mjs}).
 */
final class MeasurementCsv {

    static final String MEDIA_TYPE = "text/csv; charset=utf-8";
    static final int PAGE_SIZE = 1000;
    static final String HEADER = "timestamp_utc,device_id,heart_rate_bpm,spo2_percent,quality,source\r\n";

    private MeasurementCsv() {
    }

    /**
     * Reads the first page before answering, so an unavailable database still yields a JSON
     * 503. A failure on a later page ends the download early; the status is already sent.
     */
    static Response response(MeasurementRepository measurements, String patientId, PageQuery window) {
        Page<Measurement> first = measurements.exportPage(patientId, window.from(), window.to(), null, PAGE_SIZE);
        StreamingOutput body = output -> {
            Writer writer = new BufferedWriter(new OutputStreamWriter(output, StandardCharsets.UTF_8));
            writer.write(HEADER);
            Page<Measurement> page = first;
            while (true) {
                write(writer, page);
                if (page.nextCursor() == null) {
                    break;
                }
                writer.flush();
                page = measurements.exportPage(patientId, window.from(), window.to(),
                        Cursor.decode(page.nextCursor()), PAGE_SIZE);
            }
            writer.flush();
        };
        return Response.ok(body).type(MEDIA_TYPE)
                .header("Content-Disposition", "attachment; filename=\"smartcare-measurements.csv\"")
                .header("Cache-Control", "no-store").build();
    }

    private static void write(Writer writer, Page<Measurement> page) throws IOException {
        for (Measurement row : page.rows()) {
            writer.write(String.join(",", cell(row.acquiredAt().toString()), cell(row.deviceId()),
                    cell(row.heartRate()), cell(row.spo2()), cell(row.quality()), cell(row.source())));
            writer.write("\r\n");
        }
    }

    /** Quoted cell; a leading =, +, @ or - is prefixed with ' so spreadsheets never run it. */
    static String cell(Object value) {
        String text = value == null ? "" : value.toString();
        if (!text.isEmpty() && "=+@-".indexOf(text.charAt(0)) >= 0) {
            text = "'" + text;
        }
        return '"' + text.replace("\"", "\"\"") + '"';
    }
}
