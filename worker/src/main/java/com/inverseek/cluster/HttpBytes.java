package com.inverseek.cluster;

import java.io.*;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.Flow;

/** Limits both total body bytes and elapsed time, including a stalled response body. */
final class HttpBytes {
    private HttpBytes() { }
    static HttpResponse<byte[]> send(HttpClient client,HttpRequest request) throws Exception {
        CompletableFuture<HttpResponse<byte[]>> pending=client.sendAsync(request,ignored -> new LimitedBody());
        try { return pending.get(request.timeout().orElse(Duration.ofSeconds(10)).toMillis(),TimeUnit.MILLISECONDS); }
        catch(InterruptedException e) { pending.cancel(true); Thread.currentThread().interrupt(); throw e; }
        catch(TimeoutException e) { pending.cancel(true); throw new IOException("HTTP transfer deadline exceeded",e); }
        catch(ExecutionException e) { throw new IOException("HTTP transfer failed",e.getCause()); }
    }
    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final CompletableFuture<byte[]> result=new CompletableFuture<>();
        private final ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        private Flow.Subscription subscription;
        public CompletionStage<byte[]> getBody() { return result; }
        public void onSubscribe(Flow.Subscription value) { subscription=value; value.request(1); }
        public void onNext(List<ByteBuffer> buffers) {
            for(ByteBuffer buffer:buffers) {
                if((long)bytes.size()+buffer.remaining()>Artifacts.MAX_BYTES) {
                    subscription.cancel(); result.completeExceptionally(new IOException("HTTP body exceeds byte limit")); return;
                }
                byte[] chunk=new byte[buffer.remaining()]; buffer.get(chunk); bytes.writeBytes(chunk);
            }
            subscription.request(1);
        }
        public void onError(Throwable error) { result.completeExceptionally(error); }
        public void onComplete() { result.complete(bytes.toByteArray()); }
    }
}
