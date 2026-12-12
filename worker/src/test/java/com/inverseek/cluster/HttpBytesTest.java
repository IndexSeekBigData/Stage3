package com.inverseek.cluster;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import java.net.*;
import java.net.http.*;
import java.time.Duration;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class HttpBytesTest {
    @Test void deadlineIncludesAResponseWhoseHeadersArrivedButBodyStalled() throws Exception {
        var executor=Executors.newSingleThreadExecutor(); var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0); server.setExecutor(executor);
        CountDownLatch release=new CountDownLatch(1);
        server.createContext("/stalled",exchange -> {
            try { exchange.sendResponseHeaders(200,100); exchange.getResponseBody().write(1); exchange.getResponseBody().flush(); release.await(5,TimeUnit.SECONDS); }
            catch(InterruptedException e) { Thread.currentThread().interrupt(); } finally { exchange.close(); }
        }); server.start();
        try {
            var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/stalled")).timeout(Duration.ofMillis(300)).GET().build();
            assertTimeoutPreemptively(Duration.ofSeconds(2),()->assertThrows(java.io.IOException.class,()->HttpBytes.send(HttpClient.newHttpClient(),request)));
        } finally { release.countDown(); server.stop(0); executor.shutdownNow(); }
    }
}
