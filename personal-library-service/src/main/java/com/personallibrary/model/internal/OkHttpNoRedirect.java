package com.personallibrary.model.internal;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

import org.springframework.http.HttpStatus;

import com.personallibrary.model.ModelException;

import okhttp3.Interceptor;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * The OkHttp interceptor of the OpenAI and Anthropic SDK clients that makes them refuse every redirect: a key goes only
 * to its vendor's own origin. OkHttp follows redirects inside the client (after the application interceptors), strips
 * only {@code Authorization} on another host and not {@code x-api-key}, and the Spring AI builders offer no setting for
 * it. So this interceptor sends the request itself through a client with {@code followRedirects(false)} and
 * {@code followSslRedirects(false)}, built from the same timeouts as the calling client (connection pool, dispatcher
 * threads and the connection settings are those of OkHttp's defaults, as in the Spring AI builders), and turns a 3xx
 * into a {@link ModelException} {@code VENDOR_REDIRECT_REFUSED} that names the vendor, the status and the target's scheme
 * and host, never the path, the query or the key. It must be added as the last interceptor, after the capture.
 */
final class OkHttpNoRedirect implements Interceptor {

    /** Shares the connection pool and dispatcher of every derived client. */
    private static final OkHttpClient BASE = new OkHttpClient.Builder().followRedirects(false)
            .followSslRedirects(false).retryOnConnectionFailure(true).pingInterval(java.time.Duration.ofMinutes(1))
            .build();

    private final String vendor;

    OkHttpNoRedirect(String vendor) {
        this.vendor = vendor;
    }

    @Override
    public Response intercept(Chain chain) throws IOException {
        Request request = chain.request();
        OkHttpClient client = BASE.newBuilder()
                .connectTimeout(chain.connectTimeoutMillis(), TimeUnit.MILLISECONDS)
                .readTimeout(chain.readTimeoutMillis(), TimeUnit.MILLISECONDS)
                .writeTimeout(chain.writeTimeoutMillis(), TimeUnit.MILLISECONDS)
                .callTimeout(chain.call().timeout().timeoutNanos(), TimeUnit.NANOSECONDS).build();
        if (chain.call().isCanceled()) {
            throw new IOException("Canceled");
        }
        Response response = client.newCall(request).execute();
        if (response.code() / 100 == 3) {
            String location = response.header("Location");
            response.close();
            throw new ModelException(HttpStatus.BAD_GATEWAY, "VENDOR_REDIRECT_REFUSED", vendor + " answered HTTP "
                    + response.code() + " redirecting " + where(request, location)
                    + "; not followed (the API key goes only to the vendor's own https host)");
        }
        return response;
    }

    private static String where(Request request, String location) {
        okhttp3.HttpUrl target = location == null ? null : request.url().resolve(location);
        return target == null ? "to no usable location" : "to " + target.scheme() + "://" + target.host();
    }
}
