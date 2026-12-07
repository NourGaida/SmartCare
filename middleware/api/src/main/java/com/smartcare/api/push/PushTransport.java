package com.smartcare.api.push;

import java.io.IOException;
import java.net.URI;
import java.util.Map;

public interface PushTransport {
    Result send(URI endpoint, Map<String, String> headers, byte[] body) throws IOException, InterruptedException;
    record Result(int status, String retryAfter) {}
}
