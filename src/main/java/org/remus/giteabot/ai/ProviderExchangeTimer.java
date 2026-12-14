package org.remus.giteabot.ai;

import lombok.RequiredArgsConstructor;
import lombok.experimental.Delegate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.StreamingHttpOutputMessage;
import org.springframework.http.client.ClientHttpRequest;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.ClientHttpResponse;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.util.Map;

/**
 * Measures the HTTP exchanges with the AI provider for the model time of the current attempt
 * ({@link AuditRun#addExchangeNanos}): from sending the request until the response body is read to
 * its end (or closed). The attempt's own bookkeeping around the request (storing the interaction,
 * building the request, the client's handling of the parsed response, capturing raw payloads) is
 * left out, so the model time is essentially the time spent waiting for the provider and the
 * network. Parsing the response counts, as it happens while the body is read.
 *
 * <p>A request factory decorator rather than an interceptor: an interceptor would make the
 * {@code RestClient} buffer every request body, and agent prompts can be large. The request body is
 * still streamed, so writing it counts as part of the exchange. Outside an open attempt (connection
 * tests, model lists) requests pass through untimed. A streamed response (Ollama, llama.cpp) ends
 * when its last chunk is read.</p>
 */
public final class ProviderExchangeTimer implements ClientHttpRequestFactory {

    private final ClientHttpRequestFactory delegate;

    public ProviderExchangeTimer(ClientHttpRequestFactory delegate) {
        this.delegate = delegate;
    }

    @Override
    public ClientHttpRequest createRequest(URI uri, HttpMethod httpMethod) throws IOException {
        return new TimedRequest(delegate.createRequest(uri, httpMethod));
    }

    /** Passes everything to the real request and times its {@link #execute()}. */
    @RequiredArgsConstructor
    private static final class TimedRequest implements ClientHttpRequest, StreamingHttpOutputMessage {
        @Delegate
        private final ClientHttpRequest delegate;

        @Override
        public void setBody(Body body) {
            if (delegate instanceof StreamingHttpOutputMessage streaming) {
                streaming.setBody(body);
            } else {
                try {
                    body.writeTo(delegate.getBody());
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        }

        @Override
        public ClientHttpResponse execute() throws IOException {
            AuditRun run = AiAuditContext.currentRun();
            if (run == null || !run.isAttemptOpen()) {
                return delegate.execute();
            }
            long startNanos = System.nanoTime();
            try {
                return new TimedResponse(delegate.execute(), run, startNanos);
            } catch (IOException | RuntimeException e) {
                run.addExchangeNanos(System.nanoTime() - startNanos);
                throw e;
            }
        }
    }

    /** The provider's response; adds the exchange time to the run once its body ends or it is closed. */
    @RequiredArgsConstructor
    private static final class TimedResponse implements ClientHttpResponse {
        @Delegate
        private final ClientHttpResponse delegate;
        private final AuditRun run;
        private final long startNanos;
        private boolean stopped;
        private InputStream body;

        private void stop() {
            if (!stopped) {
                stopped = true;
                run.addExchangeNanos(System.nanoTime() - startNanos);
            }
        }

        @Override
        public InputStream getBody() throws IOException {
            if (body == null) {
                body = new EndOfBodyStream(delegate.getBody());
            }
            return body;
        }

        @Override
        public void close() {
            stop();
            delegate.close();
        }

        /** Stops the timing when the body is read to its end or closed. */
        private final class EndOfBodyStream extends FilterInputStream {

            EndOfBodyStream(InputStream in) {
                super(in);
            }

            @Override
            public int read() throws IOException {
                int b = super.read();
                if (b < 0) {
                    stop();
                }
                return b;
            }

            @Override
            public int read(byte[] buffer, int offset, int length) throws IOException {
                int n = super.read(buffer, offset, length);
                if (n < 0) {
                    stop();
                }
                return n;
            }

            @Override
            public void close() throws IOException {
                stop();
                super.close();
            }
        }
    }
}
