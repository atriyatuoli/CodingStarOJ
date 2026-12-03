package com.example.common.http;

import java.io.IOException;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;

/** Bound bytes while they arrive, including bodies without Content-Length. */
public final class LimitedHttpBodySubscriber implements HttpResponse.BodySubscriber<byte[]> {
    private final HttpResponse.BodySubscriber<byte[]> delegate = HttpResponse.BodySubscribers.ofByteArray();
    private final int limit;
    private Flow.Subscription subscription;
    private long received;

    public LimitedHttpBodySubscriber(int limit) {
        if (limit < 1) throw new IllegalArgumentException("HTTP response byte limit must be positive");
        this.limit = limit;
    }

    @Override public CompletionStage<byte[]> getBody() { return delegate.getBody(); }
    @Override public void onSubscribe(Flow.Subscription subscription) {
        this.subscription = subscription;
        delegate.onSubscribe(subscription);
    }
    @Override public void onNext(List<ByteBuffer> buffers) {
        for (ByteBuffer buffer : buffers) received += buffer.remaining();
        if (received > limit) {
            subscription.cancel();
            delegate.onError(new IOException("HTTP response exceeds the byte limit"));
        } else delegate.onNext(buffers);
    }
    @Override public void onError(Throwable error) { delegate.onError(error); }
    @Override public void onComplete() { delegate.onComplete(); }
}
