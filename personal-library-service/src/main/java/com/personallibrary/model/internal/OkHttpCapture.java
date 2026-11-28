package com.personallibrary.model.internal;

import java.io.IOException;

import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.ResponseBody;
import okio.Buffer;
import okio.BufferedSource;
import okio.ForwardingSource;
import okio.Okio;

/**
 * The OkHttp interceptor of the OpenAI and Anthropic SDK clients: records the request body as sent and the response as
 * received into the {@link RawExchange} the request belongs to. A streamed (server-sent events) response is passed on
 * untouched while a copy of every byte read is kept, so a stream cut short is recorded as far as it was received.
 * Requests that belong to no exchange pass through unchanged. Headers are never recorded.
 */
final class OkHttpCapture implements Interceptor {

    static final OkHttpCapture INSTANCE = new OkHttpCapture();

    private OkHttpCapture() {
    }

    @Override
    public okhttp3.Response intercept(Chain chain) throws IOException {
        Request request = chain.request();
        RawExchange exchange = RawExchange.forRequest(request.header(RawExchange.HEADER));
        if (request.header(RawExchange.HEADER) != null) {
            request = request.newBuilder().removeHeader(RawExchange.HEADER).build();
        }
        if (exchange == null) {
            return chain.proceed(request);
        }
        byte[] sent = null;
        if (request.body() != null) {
            Buffer buffer = new Buffer();
            request.body().writeTo(buffer);
            sent = buffer.readByteArray();
        }
        RawExchange.Attempt attempt = exchange.begin(sent);
        okhttp3.Response response;
        try {
            response = chain.proceed(request);
        } catch (IOException | RuntimeException e) {
            attempt.failure(e.getClass().getSimpleName() + ": " + e.getMessage());
            throw e;
        }
        ResponseBody body = response.body();
        if (body == null) {
            attempt.response(response.code(), new byte[0]);
            return response;
        }
        MediaType type = body.contentType();
        boolean stream = type != null && "text".equals(type.type()) && "event-stream".equals(type.subtype());
        if (!stream) {
            byte[] bytes = body.bytes();
            attempt.response(response.code(), bytes);
            return response.newBuilder().body(ResponseBody.create(type, bytes)).build();
        }
        attempt.streaming(response.code());
        BufferedSource tee = Okio.buffer(new ForwardingSource(body.source()) {
            @Override
            public long read(Buffer sink, long byteCount) throws IOException {
                long n = super.read(sink, byteCount);
                if (n > 0) {
                    Buffer copy = new Buffer();
                    sink.copyTo(copy, sink.size() - n, n);
                    byte[] bytes = copy.readByteArray();
                    attempt.received(bytes, bytes.length);
                }
                return n;
            }
        });
        return response.newBuilder().body(ResponseBody.create(tee, type, body.contentLength())).build();
    }
}
